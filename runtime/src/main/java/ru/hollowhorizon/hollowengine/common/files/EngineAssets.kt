package ru.hollowhorizon.hollowengine.common.files

import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.PackType
import net.minecraft.server.packs.resources.ResourceManager
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.addons.HollowAddonManager
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.utils.listPackResources
import java.io.ByteArrayInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream
import java.net.JarURLConnection
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.CopyOnWriteArrayList
import java.util.jar.JarFile

/** Read-only source of `assets/<namespace>/<path>` files. */
interface AssetSource {
    val id: String
    fun exists(location: ResourceLocation): Boolean
    fun open(location: ResourceLocation): InputStream?
    fun list(prefix: String = "", filter: (ResourceLocation) -> Boolean = { true }): Set<ResourceLocation>
    fun lastModifiedMillis(location: ResourceLocation): Long = -1L
}

internal fun Iterable<ResourceLocation>.filterAssets(
    prefix: String = "",
    namespace: String? = null,
    filter: (ResourceLocation) -> Boolean = { true },
): Set<ResourceLocation> {
    val clean = prefix.trim('/')
    val slash = if (clean.isEmpty()) "" else "$clean/"
    val out = LinkedHashSet<ResourceLocation>()
    for (loc in this) {
        if (namespace != null && loc.namespace != namespace) continue
        if (slash.isNotEmpty() && !loc.path.startsWith(slash) && loc.path != clean) continue
        if (filter(loc)) out += loc
    }
    return out
}

/** Reads `assets/<namespace>/<path>` directly from disk. */
class DirectoryAssetSource(override val id: String, val assetsRoot: Path) : AssetSource {
    private val root: Path = assetsRoot.toAbsolutePath().normalize()

    override fun exists(location: ResourceLocation): Boolean = resolve(location)?.let(Files::isRegularFile) == true

    override fun open(location: ResourceLocation): InputStream? =
        resolve(location)?.takeIf(Files::isRegularFile)?.let(Files::newInputStream)

    override fun lastModifiedMillis(location: ResourceLocation): Long =
        resolve(location)?.takeIf(Files::isRegularFile)?.let {
            runCatching { Files.getLastModifiedTime(it).toMillis() }.getOrDefault(-1L)
        } ?: -1L

    override fun list(prefix: String, filter: (ResourceLocation) -> Boolean): Set<ResourceLocation> {
        if (!Files.isDirectory(root)) return emptySet()
        val clean = prefix.trim('/')
        val out = LinkedHashSet<ResourceLocation>()
        val namespaces = runCatching {
            Files.list(root).use { s -> s.filter { Files.isDirectory(it, NOFOLLOW_LINKS) }.toList() }
        }.getOrDefault(emptyList())
        for (nsDir in namespaces) {
            val ns = nsDir.fileName?.toString()?.takeIf(ResourceLocation::isValidNamespace) ?: continue
            val start = if (clean.isEmpty()) nsDir else nsDir.resolve(clean).normalize()
            if (!start.startsWith(nsDir) || !Files.isDirectory(start)) continue
            runCatching {
                Files.walk(start).use { walk ->
                    walk.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) }.forEach { file ->
                        val loc = ResourceLocation.tryBuild(ns, nsDir.relativize(file).toString().replace('\\', '/'))
                        if (loc != null && filter(loc)) out += loc
                    }
                }
            }
        }
        return out
    }

    internal fun resolve(location: ResourceLocation): Path? =
        root.resolve(location.namespace).resolve(location.path).normalize()
            .takeIf { it.startsWith(root) && it != root }
}

/** Reads `assets/<namespace>/<path>` from addon jar. */
class JarAssetSource(override val id: String, val archive: File) : AssetSource {
    private val entries: Map<ResourceLocation, String> = runCatching {
        if (!archive.isFile) return@runCatching emptyMap()
        JarFile(archive).use { jar ->
            buildMap {
                jar.entries().asSequence().filterNot { it.isDirectory }.forEach { entry ->
                    val rest = entry.name.removePrefix("assets/")
                    if (rest === entry.name) return@forEach
                    val slash = rest.indexOf('/')
                    if (slash <= 0 || slash >= rest.lastIndex) return@forEach
                    ResourceLocation.tryBuild(rest.substring(0, slash), rest.substring(slash + 1))
                        ?.let { put(it, entry.name) }
                }
            }
        }
    }.onFailure { HollowEngine.LOGGER.warn("Could not index assets in {}", archive.name, it) }.getOrDefault(emptyMap())

    override fun exists(location: ResourceLocation): Boolean = location in entries

    override fun open(location: ResourceLocation): InputStream? {
        val entryName = entries[location] ?: return null
        return runCatching {
            JarFile(archive).use { jar ->
                val entry = jar.getJarEntry(entryName)?.takeUnless { it.isDirectory } ?: return@use null
                ByteArrayInputStream(jar.getInputStream(entry).use { it.readBytes() })
            }
        }.onFailure { HollowEngine.LOGGER.warn("Could not read '{}' from {}", location, archive.name, it) }.getOrNull()
    }

    override fun list(prefix: String, filter: (ResourceLocation) -> Boolean): Set<ResourceLocation> =
        entries.keys.filterAssets(prefix, filter = filter)
}

/**
 * Unified client- and server-side access to `assets/<namespace>/<path>` resources.
 *
 * - Client: local `hollowengine/assets/` overlay, active Minecraft [ResourceManager] (which already layers
 *   `hollowengine/assets`, addon jars, and resource packs), and built-in fallback when headless.
 * - Server: `hollowengine/assets/`, loaded HollowEngine addon jars ([HollowAddonManager.assetPacks]),
 *   and built-in engine classpath assets.
 */
object EngineAssets {
    private const val ASSETS_PREFIX = "assets/"

    private class ClientPackState(val manager: ResourceManager, val locations: Set<ResourceLocation>)
    private class AddonCache(val key: List<Pair<String, Long>>, val sources: List<JarAssetSource>)

    private var projectRootOverride: Path? = null

    @Volatile private var clientPack: ClientPackState? = null
    @Volatile private var clientManagerFallback: (() -> ResourceManager?)? = null

    private val extraSources = CopyOnWriteArrayList<AssetSource>()
    private val addonCacheLock = Any()
    @Volatile private var addonCache = AddonCache(emptyList(), emptyList())
    private val classpathSource by lazy { EngineClasspathAssetSource() }

    val projectRoot: Path get() = (projectRootOverride ?: DirectoryManager.HOLLOW_ENGINE).toAbsolutePath().normalize()
    val projectAssetsRoot: Path get() = projectRoot.resolve("assets").normalize()
    private fun projectSource() = DirectoryAssetSource("project", projectAssetsRoot)

    fun setClientManagerFallback(provider: () -> ResourceManager?) {
        clientManagerFallback = provider
    }

    fun onClientReload(manager: ResourceManager) {
        val locations = runCatching {
            manager.listPackResources(PackType.CLIENT_RESOURCES).mapTo(LinkedHashSet()) { it.location }
        }.onFailure { HollowEngine.LOGGER.warn("Could not index client pack resources", it) }.getOrDefault(emptySet())
        clientPack = ClientPackState(manager, locations)
    }

    fun invalidateAddons() = synchronized(addonCacheLock) {
        addonCache = AddonCache(emptyList(), emptyList())
    }

    fun registerSource(source: AssetSource): AutoCloseable {
        extraSources.add(0, source)
        return AutoCloseable { extraSources.remove(source) }
    }

    fun overrideProjectRoot(root: Path?): AutoCloseable {
        val previous = projectRootOverride
        projectRootOverride = root?.toAbsolutePath()?.normalize()
        return AutoCloseable { projectRootOverride = previous }
    }

    fun clearClientResources() {
        clientPack = null
    }

    fun projectPath(location: ResourceLocation): String = "$ASSETS_PREFIX${location.namespace}/${location.path}"

    fun locationOfProjectPath(projectPath: String): ResourceLocation? {
        val normalized = projectPath.replace('\\', '/').trimStart('/')
        if (!normalized.startsWith(ASSETS_PREFIX, ignoreCase = true)) return null
        val rest = normalized.substring(ASSETS_PREFIX.length)
        val slash = rest.indexOf('/')
        if (slash <= 0 || slash >= rest.lastIndex) return null
        return ResourceLocation.tryBuild(rest.substring(0, slash), rest.substring(slash + 1))
    }

    fun localFile(location: ResourceLocation): Path? = projectSource().resolve(location)

    fun lastModifiedMillis(location: ResourceLocation): Long =
        localSources().firstNotNullOfOrNull { it.lastModifiedMillis(location).takeIf { m -> m >= 0L } } ?: -1L

    fun exists(location: ResourceLocation, side: LogicalSide): Boolean {
        if (localSources().any { it.exists(location) }) return true
        if (side == LogicalSide.CLIENT && activeClientManager()?.getResource(location)?.isPresent == true) return true
        return serverFallbackSources().any { it.exists(location) }
    }

    fun open(location: ResourceLocation, side: LogicalSide): InputStream? {
        localSources().firstNotNullOfOrNull { it.open(location) }?.let { return it }
        if (side == LogicalSide.CLIENT) {
            activeClientManager()?.let { manager ->
                runCatching { manager.getResource(location).orElse(null)?.open() }
                    .onFailure { HollowEngine.LOGGER.warn("Could not open client asset '{}'", location, it) }
                    .getOrNull()
                    ?.let { return it }
            }
        }
        return serverFallbackSources().firstNotNullOfOrNull { it.open(location) }
    }

    fun openOrThrow(location: ResourceLocation, side: LogicalSide): InputStream =
        open(location, side) ?: throw FileNotFoundException("Resource $location not found")

    fun readBytes(location: ResourceLocation, side: LogicalSide): ByteArray? = open(location, side)?.use { it.readBytes() }

    fun readBytesOrThrow(location: ResourceLocation, side: LogicalSide): ByteArray =
        openOrThrow(location, side).use { it.readBytes() }

    fun list(
        side: LogicalSide,
        prefix: String = "",
        namespace: String? = null,
        filter: (ResourceLocation) -> Boolean = { true },
    ): Set<ResourceLocation> {
        val clean = prefix.trim('/')
        val out = LinkedHashSet<ResourceLocation>()
        val nsFilter: (ResourceLocation) -> Boolean = { (namespace == null || it.namespace == namespace) && filter(it) }
        localSources().forEach { out += it.list(clean, nsFilter) }
        val pack = if (side == LogicalSide.CLIENT) clientPack else null
        if (pack != null) {
            out += pack.locations.filterAssets(clean, namespace, filter)
        } else {
            serverFallbackSources().forEach { out += it.list(clean, nsFilter) }
        }
        return out
    }

    fun companionLocations(
        owner: ResourceLocation,
        side: LogicalSide,
        filter: (ResourceLocation) -> Boolean = { true },
    ): List<ResourceLocation> =
        list(side, prefix = CompanionMeta.companionFolderPath(owner.path), namespace = owner.namespace, filter = filter)
            .sortedBy(ResourceLocation::getPath)

    /** Computes a stable SHA-256 digest over [location] and every companion file inside `<location>.hemeta/`. */
    fun revisionOf(location: ResourceLocation, side: LogicalSide): Pair<ByteArray, String>? {
        val bytes = readBytes(location, side) ?: return null
        val digest = MessageDigest.getInstance("SHA-256")
        val folderPrefix = "${CompanionMeta.companionFolderPath(location.path)}/"
        DataOutputStream(DigestOutputStream(OutputStream.nullOutputStream(), digest)).use { out ->
            out.writeLong(bytes.size.toLong())
            out.write(bytes)
            for (child in companionLocations(location, side)) {
                val childBytes = readBytes(child, side) ?: continue
                out.writeUTF(child.path.removePrefix(folderPrefix))
                out.writeLong(childBytes.size.toLong())
                out.write(childBytes)
            }
        }
        return bytes to HexFormat.of().formatHex(digest.digest())
    }

    private fun activeClientManager(): ResourceManager? = clientPack?.manager ?: clientManagerFallback?.invoke()

    private fun localSources(): List<AssetSource> =
        if (extraSources.isEmpty()) listOf(projectSource()) else listOf(projectSource()) + extraSources

    private fun serverFallbackSources(): List<AssetSource> = addonSources() + classpathSource

    private fun addonSources(): List<JarAssetSource> {
        val packs = HollowAddonManager.assetPacks
        if (packs.isEmpty()) return emptyList()
        val key = packs.map { it.file.absolutePath to it.file.lastModified() }
        addonCache.takeIf { it.key == key }?.let { return it.sources }
        return synchronized(addonCacheLock) {
            addonCache.takeIf { it.key == key }?.let { return it.sources }
            packs.map { JarAssetSource("addon:${it.addonId}", it.file) }.also {
                addonCache = AddonCache(key, it)
            }
        }
    }
}

private class EngineClasspathAssetSource : AssetSource {
    override val id = "engine-classpath"
    private val indexed: Set<ResourceLocation> by lazy { scan() }

    private fun loaders() = listOfNotNull(Thread.currentThread().contextClassLoader, EngineAssets::class.java.classLoader).distinct()

    override fun exists(location: ResourceLocation): Boolean =
        loaders().any { it.getResource("assets/${location.namespace}/${location.path}") != null }

    override fun open(location: ResourceLocation): InputStream? =
        loaders().firstNotNullOfOrNull { it.getResourceAsStream("assets/${location.namespace}/${location.path}") }

    override fun list(prefix: String, filter: (ResourceLocation) -> Boolean): Set<ResourceLocation> =
        indexed.filterAssets(prefix, filter = filter)

    private fun scan(): Set<ResourceLocation> = buildSet {
        for (loader in loaders()) {
            runCatching { loader.getResources("assets").toList() }.getOrDefault(emptyList())
                .filter { it.protocol == "file" }
                .mapNotNull { runCatching { Path.of(it.toURI()) }.getOrNull()?.takeIf(Files::isDirectory) }
                .forEach { addAll(DirectoryAssetSource("classpath-dir", it).list()) }
            runCatching { loader.getResources("assets/hollowengine").toList() }.getOrDefault(emptyList())
                .filter { it.protocol == "jar" }
                .forEach { url ->
                    runCatching {
                        val file = File((url.openConnection() as? JarURLConnection)?.jarFileURL?.toURI() ?: return@runCatching)
                        if (file.isFile) addAll(JarAssetSource("engine-jar", file).list())
                    }
                }
        }
    }
}
