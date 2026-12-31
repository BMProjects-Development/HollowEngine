package ru.hollowhorizon.hollowengine.client.ui.ide

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.apache.logging.log4j.LogManager
import ru.hollowhorizon.hollowengine.common.config.Config
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.io.path.*

/** Only stable local project paths are accepted by the overlay. Remote tabs are ephemeral. */
internal object HollowIdeFoldingStore {
    private val file get() = Config.CONFIG_DIR.resolve("hollowengine").resolve("ide-folding.json")
    private val logger = LogManager.getLogger("HollowIde")
    private val entries: MutableMap<String, Map<String, Boolean>> by lazy {
        runCatching {
            if (file.exists()) Json.decodeFromString<Map<String, Map<String, Boolean>>>(file.readText()).toMutableMap()
            else mutableMapOf()
        }.getOrElse {
            logger.warn("Could not read IDE fold choices", it)
            mutableMapOf()
        }
    }

    fun load(path: String): Map<String, Boolean> = entries[path].orEmpty()

    fun save(path: String, choices: Map<String, Boolean>) {
        if (entries[path] == choices) return
        entries[path] = choices
        runCatching {
            val target = file
            target.createParentDirectories()
            val temporary = Files.createTempFile(target.parent, "ide-folding-", ".json")
            try {
                temporary.writeText(Json.encodeToString(entries))
                try {
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                Files.deleteIfExists(temporary)
            }
        }.onFailure { logger.warn("Could not save IDE fold choices", it) }
    }
}
