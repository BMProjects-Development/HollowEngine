package ru.hollowhorizon.hollowengine.client.ui.ide.files

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.history.UndoOwner
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileSnapshot
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeOpenFile
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.SceneEditorPanel
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.animation.AnimationFormat
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import java.io.ByteArrayOutputStream

/** A single file with an editable hierarchy and an embedded primary timeline. */
abstract class EmbeddedSceneDocument(
    initial: Content,
    internal val title: String,
    original: ByteArray,
) : HollowIdeFileDocument, UndoOwner {
    data class Content(val scene: ScenePrefab, val animation: AnimationAsset)

    class WidgetTemplate(val name: String, val labelKey: String, val create: () -> ScenePrefab)
    open val widgetTemplates: List<WidgetTemplate> get() = emptyList()

    protected abstract fun readContent(bytes: ByteArray): Content
    protected abstract fun writeContent(content: Content): ByteArray

    private fun ScenePrefab.binary() = ByteArrayOutputStream().also(::writeBinary).toByteArray()
    internal val prefabDocument = HollowIdePrefabDocument(initial.scene.binary())
    override val history get() = prefabDocument.history
    val timeline = HollowIdeAnimationDocument(AnimationFormat.write(initial.animation), history = history)
    private var originalBytes by mutableStateOf(original)
    private var reloadError by mutableStateOf<String?>(null)
    val error get() = reloadError ?: prefabDocument.error ?: timeline.error
    override val readOnly get() = error != null

    private val current by derivedStateOf {
        prefabDocument.revision
        Content(prefabDocument.authoredPrefab(), timeline.animation)
    }
    private var saved by mutableStateOf(current)
    override val isModified by derivedStateOf { !readOnly && (originalBytes.isEmpty() || current != saved) }

    @Composable
    fun Editor(file: HollowIdeOpenFile) = SceneEditorPanel(file)

    private inner class Snapshot(val content: Content) : HollowIdeFileSnapshot {
        override fun encode() = writeContent(content)
        override fun equals(other: Any?) = other is Snapshot && content == other.content
        override fun hashCode() = content.hashCode()
    }

    override fun encode() = if (readOnly) originalBytes.copyOf() else writeContent(current)
    override fun autosaveSnapshot(): HollowIdeFileSnapshot? = if (readOnly) null else Snapshot(current)

    override fun markSaved() = markSaved(Snapshot(current), encode())

    override fun markSaved(snapshot: HollowIdeFileSnapshot, bytes: ByteArray) {
        saved = (snapshot as Snapshot).content
        originalBytes = bytes
        if (saved == current) {
            prefabDocument.markSnapshotSaved()
            timeline.markSaved()
        }
    }

    override fun reload(bytes: ByteArray) {
        if (originalBytes.contentEquals(bytes)) return
        originalBytes = bytes
        try {
            val next = readContent(bytes)
            prefabDocument.reload(next.scene.binary())
            timeline.reload(AnimationFormat.write(next.animation))
            history.clear()
            reloadError = null
            saved = current
        } catch (e: Exception) {
            reloadError = e.message ?: e.javaClass.simpleName
        }
    }

    override fun close() = prefabDocument.close()
}
