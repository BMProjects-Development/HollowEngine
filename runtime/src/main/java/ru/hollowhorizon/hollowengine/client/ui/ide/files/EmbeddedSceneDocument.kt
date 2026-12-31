package ru.hollowhorizon.hollowengine.client.ui.ide.files

import androidx.compose.runtime.*
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.client.history.SnapshotStep
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.history.UndoOwner
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileSnapshot
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeOpenFile
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.SceneEditorPanel
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.SceneEditorState
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.insertBranch
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.unresolvedTargets
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.visualCopy
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldSpace
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.scene.childProblem
import ru.hollowhorizon.hollowengine.common.scene.uniqueChildName
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.UUID
import java.io.ByteArrayOutputStream

/** A single file with an editable hierarchy and an embedded primary timeline. */
abstract class EmbeddedSceneDocument<S : Any>(
    initial: Content<S>,
    internal val title: String,
    original: ByteArray,
) : HollowIdeFileDocument, UndoOwner {
    data class Content<S : Any>(val scene: ScenePrefab, val animation: AnimationAsset, val settings: S)

    var settings by mutableStateOf(initial.settings)
        private set

    protected fun changeSettings(next: S, label: UndoLabel, mergeKey: String? = null) {
        if (readOnly || next == settings) return
        history.record(SnapshotStep(this, label, settings, { settings }, ::restoreSettings), mergeKey)
        restoreSettings(next)
    }

    private fun restoreSettings(value: S) {
        settings = value
        onSettingsChanged()
    }

    protected open fun onSettingsChanged() = Unit
    open val previewWorldBackground: Boolean get() = true
    open val previewSpace: SceneWorldSpace? get() = null
    open val diagnostics: List<String> get() = emptyList()

    data class Participant(
        val id: UUID, val label: String, val rootName: String, val source: ScenePrefab,
        val placement: SceneWorldSpace, val loaded: Boolean,
        val npc: Boolean = true,
    )

    open val participants: List<Participant> get() = emptyList()
    open val participantGroup: String? get() = null
    open fun participantActions(id: UUID?): List<UiDropdownItem> = emptyList()
    open val pickingParticipant: Boolean get() = false
    open val pickingSurface: Boolean get() = false
    open fun pickParticipant(id: UUID?) = Unit
    open fun pickSurface(point: Vec3) = Unit

    override fun cancelInteraction(): Boolean {
        if (!pickingParticipant) return false
        pickParticipant(null)
        return true
    }

    class VisualCopy internal constructor(
        val original: UUID, val suggestedName: String, internal val source: ScenePrefab, internal val transform: TrsTransformF,
    )

    protected fun requestVisualCopy(original: UUID, source: ScenePrefab, preferred: String, pose: SceneWorldSpace) {
        val point = pose.position
        val transform = TrsTransformF().setCompositionOf(Vec3f(point.x.toFloat(), point.y.toFloat(), point.z.toFloat()),
            pose.rotation, source.placements.poses[emptyList()]?.scale ?: pose.scale)
        requestVisualCopy(original, source, preferred, transform)
    }

    internal fun requestVisualCopy(original: UUID, source: ScenePrefab, preferred: String, transform: TrsTransformF) {
        configureVisualCopy(VisualCopy(original, prefabDocument.root.uniqueChildName(preferred), source, transform))
    }

    protected open fun configureVisualCopy(copy: VisualCopy) {
        insertVisualCopy(copy, copy.suggestedName, hideOriginal = false)
    }

    fun canInsertCopy(name: String) = name.isNotBlank() && prefabDocument.root.child(name.trim()) == null

    protected fun insertVisualCopy(copy: VisualCopy, name: String, hideOriginal: Boolean): Boolean {
        if (readOnly || !canInsertCopy(name)) return false
        val root = prefabDocument.root
        val branch = copy.source.visualCopy(copy.transform, copy.original.takeIf { hideOriginal })
        if (branch.childProblem(root) != null) return false
        val edit = branch.insertion(root, name.trim())
        val editor = prefabDocument.existingEditorState as? SceneEditorState
        return if (editor == null) prefabDocument.edit(edit) else insertBranch(editor, root, edit)
    }

    @Composable
    open fun RootInspector() = Unit

    class WidgetTemplate(val name: String, val labelKey: String, val create: () -> ScenePrefab)
    open val widgetTemplates: List<WidgetTemplate> get() = emptyList()

    protected abstract fun readContent(bytes: ByteArray): Content<S>
    protected abstract fun writeContent(content: Content<S>): ByteArray

    private fun ScenePrefab.binary() = ByteArrayOutputStream().also(::writeBinary).toByteArray()
    internal val prefabDocument = HollowIdePrefabDocument(initial.scene.binary())
    override val history get() = prefabDocument.history
    val timeline = EditableAnimation(initial.animation, history)
    internal val missingTargets by derivedStateOf {
        prefabDocument.targetsRevision
        timeline.animation.unresolvedTargets(prefabDocument.root)
    }
    private var originalBytes by mutableStateOf(original)
    private var reloadError by mutableStateOf<String?>(null)
    val error get() = reloadError ?: prefabDocument.error
    override val readOnly get() = error != null

    private val authoredScene by derivedStateOf {
        prefabDocument.revision
        prefabDocument.authoredPrefab()
    }
    private val current by derivedStateOf { Content(authoredScene, timeline.animation, settings) }
    protected val content get() = current

    protected fun changeContent(next: Content<S>, label: UndoLabel) {
        if (readOnly || next == current) return
        history.transaction(label) {
            if (next.scene != authoredScene) {
                val previous = authoredScene
                prefabDocument.rebuildFromPrefab(next.scene)
                history.record(SnapshotStep(prefabDocument, label, previous, { authoredScene }, prefabDocument::rebuildFromPrefab))
            }
            timeline.edit(label = label) { next.animation }
            changeSettings(next.settings, label)
        }
    }
    private var saved by mutableStateOf<Content<*>>(current)
    override val isModified by derivedStateOf { !readOnly && (originalBytes.isEmpty() || current != saved) }

    @Composable
    fun Editor(file: HollowIdeOpenFile) = SceneEditorPanel(file)

    private class Snapshot<S : Any>(val content: Content<S>, val write: (Content<S>) -> ByteArray) : HollowIdeFileSnapshot {
        override fun encode() = write(content)
        override fun equals(other: Any?) = other is Snapshot<*> && content == other.content
        override fun hashCode() = content.hashCode()
    }

    override fun encode() = if (readOnly) originalBytes.copyOf() else writeContent(current)
    override fun autosaveSnapshot(): HollowIdeFileSnapshot? = if (readOnly) null else Snapshot(current, ::writeContent)

    override fun markSaved() = markSaved(Snapshot(current, ::writeContent), encode())

    override fun markSaved(snapshot: HollowIdeFileSnapshot, bytes: ByteArray) {
        saved = (snapshot as Snapshot<*>).content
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
            timeline.replace(next.animation)
            restoreSettings(next.settings)
            history.clear()
            reloadError = null
            saved = current
        } catch (e: Exception) {
            reloadError = e.message ?: e.javaClass.simpleName
        }
    }

    override fun close() = prefabDocument.close()
}
