@file:OptIn(kotlinx.serialization.InternalSerializationApi::class, ExperimentalAtomicApi::class)

package ru.hollowhorizon.hollowengine.common.config

import kotlinx.coroutines.*
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.serializer
import net.peanuuutz.tomlkt.TomlTable
import org.apache.logging.log4j.LogManager
import ru.hollowhorizon.hollowengine.common.config.properties.ConfigProperty
import ru.hollowhorizon.hollowengine.common.config.properties.Properties
import ru.hollowhorizon.hollowengine.common.utils.ObservableList
import ru.hollowhorizon.hollowengine.common.utils.ObservableMap
import ru.hollowhorizon.hollowengine.common.utils.ObservableSet
import ru.hollowhorizon.hollowengine.common.utils.toml.toml
import java.nio.file.*
import java.nio.file.StandardWatchEventKinds.ENTRY_CREATE
import java.nio.file.StandardWatchEventKinds.ENTRY_DELETE
import java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.io.path.readText

open class Config {
    val properties = Properties { markDirty() }
    private lateinit var configFile: Path
    private val isDirty = AtomicBoolean(false)
    private val saveLock = Any()
    private var lastSaveTime = 0L
    private var lastWrittenContent: String? = null

    fun initialize() {
        javaClass.getAnnotation(ConfigName::class.java)?.let { annotation ->
            val name = annotation.name
            loadOrCreateConfig(CONFIG_DIR.resolve("${name.removeSuffix(".toml")}.toml"))
            registerFileWatcher()
        } ?: run {
            throw IllegalStateException("Config class ${javaClass.simpleName} must be annotated with @ConfigName")
        }
    }

    internal fun loadOrCreateConfig(file: Path) {
        configFile = file
        ensureConfigDirectoryExists()
        try {
            if (Files.exists(configFile)) {
                if (!load()) {
                    LOGGER.warn("Config could not be loaded: {}", configFile.fileName)
                } else {
                    LOGGER.info("Config loaded: {}", configFile.fileName)
                }
            } else {
                save(force = true)
                LOGGER.info("Config created: {}", configFile.fileName)
            }
        } catch (e: Exception) {
            LOGGER.error("Failed to load config {}", configFile.fileName, e)
            createBackupAndRegenerate("errored")
        }
    }

    private fun backupFile(suffix: String): Path {
        val timestamp = LocalDateTime.now().format(BACKUP_TIMESTAMP_FORMAT)
        return configFile.resolveSibling("${configFile.fileName}.${timestamp}_$suffix")
    }

    private fun createBackupAndRegenerate(suffix: String) {
        try {
            if (Files.exists(configFile)) {
                val backup = backupFile(suffix)
                Files.copy(configFile, backup, StandardCopyOption.REPLACE_EXISTING)
                LOGGER.warn("Config backed up as: $backup")
            }
            properties.clearOrphanedKeys()
            save(force = true)
            LOGGER.info("Config regenerated after error: {}", configFile.fileName)
        } catch (e: Exception) {
            LOGGER.error("Critical: Failed to regenerate config {}", configFile.fileName, e)
        }
    }

    private fun registerFileWatcher() {
        val parentDir = configFile.parent
        try {
            val key = parentDir.register(fileWatcher, ENTRY_MODIFY, ENTRY_CREATE, ENTRY_DELETE)
            val entry = FileWatcherEntry(this, configFile, configFile.fileName.toString())
            configRegistrations.compute(key) { _, entries -> entries.orEmpty() + (entry.fileName to entry) }
        } catch (e: Exception) {
            LOGGER.warn("Failed to register file watcher for {}", configFile.fileName, e)
        }
    }

    private fun ensureConfigDirectoryExists() {
        val dir = configFile.parent
        if (!Files.exists(dir)) {
            Files.createDirectories(dir)
        }
    }

    @PublishedApi
    internal fun markDirty() {
        if (isDirty.compareAndSet(expectedValue = false, newValue = true)) {
            saveExecutor.schedule(::flushPending, SAVE_DELAY_MS, TimeUnit.MILLISECONDS)
        }
    }

    /** Also wait for an in-flight write when the client is stopping. */
    internal fun flushPending() {
        synchronized(saveLock) {
            if (isDirty.compareAndSet(expectedValue = true, newValue = false)) save(force = true)
        }
    }

    open fun save(force: Boolean = false) {
        synchronized(saveLock) {
            val now = System.currentTimeMillis()
            if (!force && now - lastSaveTime < MIN_SAVE_INTERVAL_MS) {
                return
            }

            try {
                val content = toml.encodeToString(properties.serialize())
                val tempFile = configFile.resolveSibling("${configFile.fileName}.tmp")
                Files.writeString(tempFile, content)
                Files.move(tempFile, configFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)

                lastWrittenContent = content
                lastSaveTime = now
                LOGGER.debug("Config saved: {}", configFile.fileName)
            } catch (e: Exception) {
                LOGGER.error("Failed to save config {}", configFile.fileName, e)
                isDirty.store(true)
            }
        }
    }

    /** An event from our own atomic move can arrive after the next edit, before its scheduled save. */
    internal fun reloadIfChanged() {
        synchronized(saveLock) {
            val saved = lastWrittenContent
            if (saved != null && runCatching { configFile.readText() }.getOrNull() == saved) return
            load()
        }
    }

    private fun fileRemoved() {
        synchronized(saveLock) {
            lastWrittenContent = null
            onConfigRemoved()
        }
    }

    open fun load(): Boolean = synchronized(saveLock) {
        lastWrittenContent = null
        try {
            val table = toml.decodeFromString<TomlTable>(configFile.readText())
            applyConfig(table)
            LOGGER.info("Config reloaded: {}", configFile.fileName)
            true
        } catch (e: Exception) {
            handleLoadFailure(configFile.fileName, e)
            false
        }
    }

    protected open fun applyConfig(table: TomlTable) {
        properties.deserialize(table)
    }

    protected open fun handleLoadFailure(fileName: Path, error: Exception) {
        LOGGER.error("Error loading config {}: {}", fileName, error.message)
        createBackupAndRegenerate("errored")
    }

    protected open fun onConfigRemoved() = Unit

    fun <T> property(value: T) = properties.add(value)

    /** An explicit nullable serializer keeps the type known even when the initial value is null. */
    inline fun <reified T : Any> nullableProperty(value: T? = null): ConfigProperty<T?> =
        properties.add(value, serializer<T?>())

    inline fun <reified T : Any> list(vararg value: T): ConfigProperty<List<T>> =
        properties.add<List<T>>(ObservableList(mutableListOf(*value), onChange = { markDirty() }, T::class.serializer()))

    inline fun <reified T : Any> set(vararg value: T): ConfigProperty<Set<T>> =
        properties.add<Set<T>>(ObservableSet(mutableSetOf(*value), onChange = { markDirty() }, T::class.serializer()))

    inline fun <reified K : Any, reified V : Any> map(vararg pair: Pair<K, V>): ConfigProperty<Map<K, V>> =
        properties.add<Map<K, V>>(
            ObservableMap(
                mutableMapOf(*pair),
                onChange = { markDirty() },
                K::class.serializer(),
                V::class.serializer()
            )
        )

    companion object {
        private val LOGGER = LogManager.getLogger()
        private const val SAVE_DELAY_MS = 2000L
        private const val MIN_SAVE_INTERVAL_MS = 1000L
        private const val FILE_STABLE_CHECK_INTERVAL_MS = 150L
        private const val FILE_STABLE_MAX_WAIT_MS = 3000L
        private val BACKUP_TIMESTAMP_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")

        val CONFIG_DIR: Path = Paths.get("config").toAbsolutePath()

        private val fileWatcher = FileSystems.getDefault().newWatchService()
        /** Watched configs by directory, then by file name: every config in a directory shares its key. */
        private val configRegistrations = ConcurrentHashMap<WatchKey, Map<String, FileWatcherEntry>>()
        private val saveExecutor = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "Config-Save-Thread").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }
        }
        private val watchDispatcher = Executors.newFixedThreadPool(1) { runnable ->
            Thread(runnable, "Config-Watcher-Thread").apply {
                isDaemon = true
            }
        }.asCoroutineDispatcher()

        @JvmStatic
        @JvmOverloads
        fun startObserver(scope: CoroutineScope = CoroutineScope(watchDispatcher)) {
            scope.launch {
                while (isActive) {
                    try {
                        val key = fileWatcher.take() ?: continue
                        val entries = configRegistrations[key] ?: continue

                        key.pollEvents().mapNotNull { entries[it.context()?.toString()] }.distinct()
                            .forEach { entry -> waitForFileStable(entry) }

                        if (!key.reset()) {
                            configRegistrations.remove(key)
                        }
                    } catch (_: InterruptedException) {
                        break
                    } catch (e: CancellationException) {
                        break
                    } catch (e: Exception) {
                        LOGGER.error("Error in config file watcher", e)
                    }
                }
            }
        }

        private suspend fun waitForFileStable(entry: FileWatcherEntry) {
            val configPath = entry.configPath
            val startTime = System.currentTimeMillis()

            delay(FILE_STABLE_CHECK_INTERVAL_MS)

            var lastModified = try {
                Files.getLastModifiedTime(configPath).toMillis()
            } catch (_: NoSuchFileException) {
                entry.config.fileRemoved()
                return
            } catch (_: Exception) {
                return
            }

            while (System.currentTimeMillis() - startTime < FILE_STABLE_MAX_WAIT_MS) {
                delay(FILE_STABLE_CHECK_INTERVAL_MS)
                val currentModified = try {
                    Files.getLastModifiedTime(configPath).toMillis()
                } catch (_: NoSuchFileException) {
                    entry.config.fileRemoved()
                    return
                } catch (_: Exception) {
                    return
                }

                if (currentModified == lastModified) {
                    entry.config.reloadIfChanged()
                    return
                }
                lastModified = currentModified
            }
        }
    }

    private data class FileWatcherEntry(val config: Config, val configPath: Path, val fileName: String)
}


