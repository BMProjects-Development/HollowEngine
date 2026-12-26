package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mojang.blaze3d.systems.RenderSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeShaderGraphDocument
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxShaders
import ru.hollowhorizon.hollowengine.client.ui.docking.DockItem
import ru.hollowhorizon.hollowengine.client.ui.ide.remote.RemoteProjectAnalysis
import ru.hollowhorizon.hollowengine.client.ui.ide.remote.RemoteProjectDocument
import ru.hollowhorizon.hollowengine.client.utils.IconHelper
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager.fromReadablePath
import java.nio.file.Files
import java.util.*

internal enum class HollowIdeFileOperationResult {
    Success, InvalidName, AlreadyExists, NotFound,
}

class HollowIdeOpenFile internal constructor(
    val path: String,
    val type: HollowIdeFileType,
    val document: HollowIdeFileDocument,
    initialContent: ByteArray = document.encode(),
    internal val remote: RemoteProjectDocument? = null,
    private val remoteSourcePath: String? = null,
    internal val analysisProject: RemoteProjectAnalysis? = null,
) {
    private var dirtyState by mutableStateOf(false)
    val dirty: Boolean get() = dirtyState || (type.tracksDocumentChanges && document.isModified)
    internal val needsSave: Boolean get() = !readOnly && (dirty || document.isModified || autosaveInFlight)
    internal var externalTextRevision by mutableStateOf(0L)
        private set
    private var saveHandler: (() -> Boolean)? = null
    internal var remoteSourceBytes by mutableStateOf(initialContent.takeIf { remote != null && !type.requiresContent })
        private set

    val readOnly: Boolean get() = document.readOnly

    /** Path relative to the project root, suitable for file matching and resolving siblings. */
    val projectPath: String get() = remoteLanguagePath ?: path
    val isRemote: Boolean get() = analysisProject != null
    val projectRevision: Long get() = analysisProject?.observableRevision ?: 0L

    /** Reads a project-relative dependency from the same project as this tab. */
    suspend fun readProjectFile(path: String): ByteArray? = readProjectFile(path, Int.MAX_VALUE)

    internal suspend fun readProjectFile(path: String, maxBytes: Int): ByteArray? {
        analysisProject?.let { return it.readBytes(path)?.takeIf { bytes -> bytes.size <= maxBytes } }
        return withContext(Dispatchers.IO) {
            val source = runCatching { path.toPathInsideRoot() }.getOrNull() ?: return@withContext null
            if (!Files.isRegularFile(source)) return@withContext null
            val resolved = source.toRealPath()
            if (!resolved.startsWith(DirectoryManager.HOLLOW_ENGINE.toRealPath()) || Files.size(resolved) > maxBytes) return@withContext null
            if (maxBytes == Int.MAX_VALUE) Files.readAllBytes(resolved)
            else Files.newInputStream(resolved).use { it.readNBytes(maxBytes + 1).takeIf { data -> data.size <= maxBytes } }
        }
    }

    internal val remoteLanguagePath: String? get() = remote?.path ?: remoteSourcePath
    internal val hasUnsavedChanges: Boolean get() = !readOnly && (dirty || document.isModified)
    val virtual: Boolean get() = remote != null || path.isVirtualIdePath()
    val text: String get() = requireNotNull(textOrNull) { "File '$path' is not a text document" }
    internal val textOrNull: String? get() = (document as? HollowIdeTextDocument)?.text
    val id: String = fileDockItemId(path)
    val title: String get() = HollowIdeVirtualSubfiles.displayName(projectPath).ifEmpty { path }
    internal val fileSync =
        if (!readOnly && !virtual && (document is HollowIdeTextDocument || document.autosaveSnapshot() != null)) {
            HollowIdeFileSync(path.fromReadablePath().toPath(), initialContent)
        } else null
    internal val textFileSync get() = fileSync.takeIf { document is HollowIdeTextDocument }
    internal var documentAutosave: Job? = null
    internal var autosaveInFlight = false

    fun dockItem(): DockItem {
        val label = if (remote == null) title else "hollowengine.gui.ide.remote.tab".lang(title)
        return DockItem(id, label, IconHelper.forPath(remoteLanguagePath ?: path).toString(), dirty = hasUnsavedChanges)
    }

    fun update(next: String) {
        val textDocument = document as? HollowIdeTextDocument ?: return
        if (textDocument.update(next)) dirtyState = true
    }

    fun markDirty() {
        if (!readOnly) dirtyState = true
    }

    fun updateDirty(modified: Boolean) {
        if (!readOnly) dirtyState = modified
    }

    fun save(): Boolean = saveHandler?.invoke() == true

    internal fun attachSaveHandler(handler: () -> Boolean) {
        saveHandler = handler
    }

    fun markSaved() {
        if (readOnly) return
        document.markSaved()
        dirtyState = false
        if (remote == null) onLocalSave()
    }

    internal fun markSaved(snapshot: HollowIdeFileSnapshot, bytes: ByteArray) {
        if (readOnly) return
        document.markSaved(snapshot, bytes)
        dirtyState = false
        if (remote == null) onLocalSave()
    }

    private fun onLocalSave() {
        SceneAssetDrop.onLocalFileSaved(path)
        val saved = (document as? HollowIdeShaderGraphDocument)?.graph ?: return
        val location = ShaderMaterials.locationOf(path)
        RenderSystem.recordRenderCall {
            ShaderMaterials.changed(location, saved)
            VfxShaders.invalidate(location)
        }
    }

    fun markSavedIfText(savedText: String) {
        if (readOnly) return
        if (text == savedText) dirtyState = false
    }

    fun refresh(bytes: ByteArray) {
        if (hasUnsavedChanges) return
        document.reload(bytes)
    }

    internal fun replaceRemoteContent(bytes: ByteArray) {
        document.reload(bytes)
        if (remoteSourceBytes != null) remoteSourceBytes = bytes
        markSaved()
        dirtyState = false
        externalTextRevision++
    }

    internal fun markSavedIfContent(saved: ByteArray) {
        if (encode().contentEquals(saved)) markSaved() else updateDirty(true)
    }

    internal fun reloadExternal(): Boolean = fileSync?.reloadIfChanged { bytes ->
        document.reload(bytes)
        dirtyState = false
        if (textOrNull != null) externalTextRevision++
    } == true

    fun refreshReadOnly(next: String) {
        val textDocument = document as? HollowIdeTextDocument ?: return
        if (!readOnly) return
        if (textDocument.text == next) return
        textDocument.refresh(next)
        dirtyState = false
        externalTextRevision++
    }

    fun encode(): ByteArray = document.encode()

    fun close() {
        documentAutosave?.cancel()
        if (documentAutosave != null) fileSync?.invalidatePendingSaves()
        document.close()
    }
}

internal fun fileDockItemId(path: String): String =
    "ide-file-" + Base64.getUrlEncoder().withoutPadding().encodeToString(path.toByteArray())
