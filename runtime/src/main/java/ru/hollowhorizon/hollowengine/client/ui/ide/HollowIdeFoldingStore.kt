package ru.hollowhorizon.hollowengine.client.ui.ide

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.apache.logging.log4j.LogManager
import ru.hollowhorizon.hollowengine.client.ui.widgets.EditableFieldFoldKey
import ru.hollowhorizon.hollowengine.client.ui.widgets.TextFieldFolding
import ru.hollowhorizon.hollowengine.common.config.Config
import ru.hollowhorizon.hollowengine.common.scripting.ide.CodeFold
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.io.path.createParentDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

@Serializable
internal data class StoredIdeFoldKey(
    val header: String,
    val placeholder: String,
    val prefixLength: Int,
    val occurrence: Int,
)

/** Per-file manual fold choices, kept in the user's IDE config between game runs. */
internal object HollowIdeFoldingStore {
    private val logger = LogManager.getLogger("HollowIde")
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }
    private val file get() = Config.CONFIG_DIR.resolve("hollowengine").resolve("ide-folding.json")
    private var loaded = false
    private val entries = LinkedHashMap<String, List<StoredIdeFoldKey>>()

    fun restore(path: String, document: String, folds: List<CodeFold>, folding: TextFieldFolding): Boolean {
        load()
        val saved = entries[path] ?: return false
        folding.restoreCollapsed(document, folds, saved.map(StoredIdeFoldKey::toFoldKey).toSet())
        return true
    }

    fun save(path: String, folding: TextFieldFolding) {
        load()
        entries[path] = folding.collapsedKeys().map(EditableFieldFoldKey::toStored)
        try {
            val target = file
            target.createParentDirectories()
            val temporary = target.resolveSibling("${target.fileName}.tmp")
            temporary.writeText(json.encodeToString(entries))
            try {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (error: Exception) {
            logger.warn("Could not save fold state for '{}'", path, error)
        }
    }

    private fun load() {
        if (loaded) return
        loaded = true
        val source = file
        if (!source.exists()) return
        try {
            entries.putAll(json.decodeFromString<Map<String, List<StoredIdeFoldKey>>>(source.readText()))
        } catch (error: Exception) {
            logger.warn("Could not read IDE fold state", error)
        }
    }
}

private fun EditableFieldFoldKey.toStored() =
    StoredIdeFoldKey(header, placeholder, prefixLength, occurrence)

private fun StoredIdeFoldKey.toFoldKey() =
    EditableFieldFoldKey(header, placeholder, prefixLength, occurrence)
