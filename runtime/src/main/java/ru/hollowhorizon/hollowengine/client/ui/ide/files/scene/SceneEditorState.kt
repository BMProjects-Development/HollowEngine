package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.setValue
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.editor.*
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.ui.UiEvent
import ru.hollowhorizon.hollowengine.client.ui.UiPointer
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeVfxDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.AnimationBoneGizmoTarget
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.SceneMotionGizmoTarget
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.*
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.worldPointer
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.PlaybackPreview
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.widgets.OrbitCameraTurn
import ru.hollowhorizon.hollowengine.client.ui.widgets.SceneViewportState
import ru.hollowhorizon.hollowengine.common.animation.NodeTrackProperty
import ru.hollowhorizon.hollowengine.common.models.AnimatorComponent
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.UiHierarchy
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSurface
import ru.hollowhorizon.hollowengine.common.ui.scene.UiWidget
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeSpec
import ru.hollowhorizon.hollowengine.common.vfx.keyString
import java.util.*

/**
 * Unified editor state for both `.prefab` and `.vfx` scenes: owns the offscreen preview camera,
 * tree selection/expansion, unified [GizmoSession], and live VFX simulation state.
 */
internal class SceneEditorState(
    val prefabDocument: HollowIdePrefabDocument,
    val vfxDocument: HollowIdeVfxDocument,
    val isVfxFile: Boolean,
    val assetPath: String = "",
    onProjectFilesChanged: () -> Unit = {},
) : VfxInspectorState() {
    val root: SceneObject get() = prefabDocument.root
    val preview = VfxPreviewState()
    val ui = SceneUiWorkspace(this)
    val playbackPreview = PlaybackPreview()
    val animations = SceneAnimationHost(
        assetPath = assetPath,
        prefabDocument = prefabDocument,
        preview = preview,
        onProjectFilesChanged = onProjectFilesChanged,
    )
    val hasLivePreview: Boolean get() = isVfxFile || animations.hasActiveTimeline || hasSimulatableComponents(root)
    var isPlaying by mutableStateOf(true)
    var keyMenu by mutableStateOf<UiRect?>(null)
    var newAnimDialogOpen by mutableStateOf(false)

    var selectionCleared by mutableStateOf(false)
        private set
    var selectionRevision by mutableIntStateOf(0)
        private set
    var selectedAddress by mutableStateOf<SceneAddress?>(null)
        private set
    var selectedComponent by mutableStateOf<UUID?>(null)
        private set

    val expanded = mutableStateSetOf<String>()
    var rootExpanded by mutableStateOf(true)

    val gizmo = GizmoSession(GizmoProjector(), GizmoSnapping.MODEL)
    val cameraTurn = OrbitCameraTurn(preview)

    var viewportBounds = UiRect.Zero
    var pointerX = 0f
    var pointerY = 0f
    var readout by mutableStateOf<GizmoReadout?>(null)

    private val initialView = preview.viewport.viewpoint()
    private data class SavedView(val camera: SceneViewportState.Viewpoint, val needsFrame: Boolean)
    private val viewpoints = mutableMapOf<SceneAddress?, SavedView>()
    private var needsFrame = true

    init {
        preview.worldSpace = { animations.embedded?.previewSpace ?: SceneWorldSpace.IDENTITY }
        preview.viewport.effectClock = { animations.session?.timeline?.currentTime ?: preview.time }
        preview.viewport.debugDraw = { lines ->
            val selected = selectedAddress?.let(preview::node) ?: preview.previewRoot
            if (selected != null) lines.surfaceGuides(selected)
        }
        preview.selectedNode = { selectedAddress?.let(::displayNode) }
        preview.viewport.additionalSkeletons = {
            if (ui.mode != SurfaceMode.WORLD) emptyList()
            else {
                val hidden = animations.participants.hiddenOriginals
                animations.participants.actors.values.mapNotNull { if (it.visible && it.source.id !in hidden) it.root else null }
            }
        }
        preview.viewport.selectedComponentId = { selectedComponent }
        preview.selection = {
            selectedAddress?.let { address ->
                displayNode(address)?.let { node -> Vec3f(node.worldTransform.getTranslation()) }
            }
        }
        playbackPreview.onReset = {
            preview.data = playbackPreview.values
            preview.restart()
            animations.session?.timeline?.applyCurrentTime(0f)
        }
    }

    fun config(owner: ComponentOwner, id: UUID) = animations.inspectorSpec(owner, id)

    fun editConfig(owner: ComponentOwner, id: UUID, next: ComponentConfig, mergeKey: String?, label: UndoLabel? = null) {
        if (owner.isRemoved || owner.scene !== root.scene || prefabDocument.readOnly) return
        val current = owner.component(id) as? ComponentConfig ?: return
        if (current.type != next.type) return
        val change = animations.recordEdit(owner, id, next) ?: return
        if (owner is SceneObject && change.isType<VfxNodeSpec>() && VfxBranch.settingsBinding(owner) == id) {
            vfxDocument.editNodeSpec(owner.address, change, mergeKey, label)
        } else {
            val enabled = owner.componentEnabled(id)
            prefabDocument.edit(SceneEdit.Component(owner.ownerAddress, id, current.encode(enabled), change.encode(enabled)), mergeKey)
        }
    }

    fun gizmoHost(selected: SceneAddress?): SceneGizmoHost? {
        val address = selected ?: return null
        val node = vfxDocument.node(address) ?: return null
        return EditorGizmoHost(address, node)
    }

    fun gizmoTarget(address: SceneAddress): GizmoTarget? {
        if (address.isExternal) {
            val timeline = animations.session ?: return null
            val actor = animations.participants.actors[address.owner] ?: return null
            if (address.isScene) return SceneMotionGizmoTarget(timeline, address)
            val pose = actor.root.resolveRelative(address.path) ?: return null
            if (SceneConstraintSolver.hasEffectiveConstraint(pose)) return null
            return AnimationBoneGizmoTarget(timeline, pose, address)
        }
        val node = vfxDocument.node(address) ?: return null
        if (node === root || node.hasType<UiWidget>(true)) return null
        val pose = preview.node(address) ?: return null
        if (SceneConstraintSolver.hasEffectiveConstraint(pose)) return null
        val session = animations.session
        if (session != null && animations.document?.readOnly != true) {
            val path = PrefabOpEditor.relativePath(root, node)
            val target = session.addressFor(path, node.name)
            if (session.isRecording || session.isBoneAnimated(target) || session.hasHeldBone(target))
                return AnimationBoneGizmoTarget(session, pose, target)
        }
        return SceneObjectGizmoTarget(prefabDocument, node, pose)
    }

    fun beginGesture() {
        prefabDocument.history.begin()
    }

    fun endGesture() {
        prefabDocument.history.commit()
    }

    fun clearSelection() {
        ui.cancel()
        selectNode(null)
        selectionCleared = true
    }

    fun selectNode(address: SceneAddress?) {
        if (ui.select(address)) return
        select(address, null)
    }

    fun selectComponent(address: SceneAddress, componentId: UUID) {
        if (ui.select(address)) return
        select(address, componentId)
    }

    private fun select(address: SceneAddress?, componentId: UUID?) {
        gizmo.settle()
        selectionRevision++
        animations.playbackPick = null
        animations.audioPickId = null
        animations.clipPickId = null
        selectionCleared = false
        selectedAddress = address
        selectedComponent = componentId
        animations.syncSelection(address, componentId)
    }

    fun pointerMenuRect(pointer: UiPointer = UiPointer.Unknown): UiRect {
        if (pointer.isKnown) return UiRect(pointer.x, pointer.y, 0f, 0f)
        val x = if (pointerX.isFinite() && pointerX > 0f) viewportBounds.x + pointerX else viewportBounds.x + viewportBounds.width * 0.5f
        val y = if (pointerY.isFinite() && pointerY > 0f) viewportBounds.y + pointerY else viewportBounds.y + viewportBounds.height * 0.5f
        return UiRect(x, y, 0f, 0f)
    }

    fun revealNode(address: SceneAddress?) {
        when {
            address == null -> rootExpanded = true
            address.isExternal -> {
                expanded.remove(ParticipantsId)
                expanded.add(SceneAddress.scene(address.owner).participantRowId())
                expanded.add(address.participantRowId())
            }
            else -> expanded.add(address.keyString())
        }
    }

    fun displayAddress(node: SceneObject): SceneAddress {
        val actor = animations.participants.actors.values.firstOrNull { it.root.scene === node.scene }
            ?: return node.address
        return SceneAddress.external(actor.source.id, requireNotNull(actor.root.selfAddressOf(node)))
    }

    private fun displayNode(address: SceneAddress): SceneObject? =
        if (address.isExternal) animations.participants.actors[address.owner]?.root?.resolveRelative(address.path)
        else preview.node(address)?.let { UiHierarchy.surfaceOf(it) ?: it }

    fun nodeEnabled(node: SceneObject): Boolean {
        if (node.isRemoved) return false
        return nodeEnabled(node.address)
    }

    fun nodeEnabled(address: SceneAddress): Boolean {
        if (hasLivePreview) {
            preview.revision
            return preview.node(address)?.takeUnless { it.isRemoved }?.enabled
                ?: vfxDocument.node(address)?.takeUnless { it.isRemoved }?.enabled
                ?: false
        }
        return vfxDocument.node(address)?.takeUnless { it.isRemoved }?.enabled ?: false
    }

    fun setNodeEnabled(address: SceneAddress, enabled: Boolean): Boolean {
        if (vfxDocument.readOnly) return false
        val node = vfxDocument.node(address) ?: return false
        val session = animations.session
        if (node !== root && session != null && animations.document?.readOnly != true) {
            val target = session.addressFor(node, root)
            if (session.isRecording || session.isBoneAnimated(target, NodeTrackProperty.ENABLED)) {
                session.editBoneShown(target, enabled, node.enabled)
                return session.isBoneShown(target, node.enabled) == enabled
            }
        }
        return vfxDocument.setNodeEnabled(address, enabled)
    }

    val viewportRoot: SceneObject?
        get() = if (ui.mode == SurfaceMode.VIEW) ui.viewAddress?.let(preview::node) else preview.previewRoot

    private val stageCamera get() = animations.hasPrimary && ui.mode != SurfaceMode.VIEW

    private fun cameraPointer(event: UiEvent, rect: UiRect) =
        preview.viewport.worldPointer(rect, event.localX, event.localY, viewportRoot, animations.embedded?.previewSpace)

    fun beginCameraDrag(event: UiEvent, rect: UiRect) {
        cameraTurn.cancel()
        val depth = if (stageCamera && event.button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            cameraPointer(event, rect).navigationDepth(preview.distance)
        } else null
        preview.viewport.beginCameraDrag(rect.height, depth ?: preview.distance)
    }

    fun dragCamera(pan: Boolean, event: UiEvent) {
        needsFrame = false
        if (pan) preview.pan(event.dragTotalX, event.dragTotalY)
        else preview.orbit(event.dragTotalX, event.dragTotalY)
    }

    fun zoomCamera(event: UiEvent, rect: UiRect) {
        if (event.scrollY == 0f) return
        needsFrame = false
        if (stageCamera) {
            preview.viewport.zoomWorld(event.scrollY, cameraPointer(event, rect))
        } else preview.zoom(event.scrollY)
    }

    fun changeView(view: SceneAddress?) {
        cameraTurn.cancel()
        if (ui.viewAddress == view) return
        viewpoints[ui.viewAddress] = SavedView(preview.viewport.viewpoint(), needsFrame)
        val saved = viewpoints[view]
        preview.viewport.restore(saved?.camera ?: initialView)
        needsFrame = saved?.needsFrame ?: true
    }

    fun frameIfNeeded() {
        if (!needsFrame || (!ui.mode.spatial && !ui.showsStage) || isVfxFile) return
        val display = viewportRoot ?: return
        if (preview.viewport.frameBounds(display, world = stageCamera)) needsFrame = false
    }

    fun frameSelection(): Boolean {
        val selected = selectedAddress?.let(::displayNode) ?: viewportRoot ?: return false
        val root = viewportRoot ?: return false
        val space = root.childScope as? LocalSceneScope ?: root.spatialScope
        val node = selected.takeIf { it.spatialScope === space && !(stageCamera && it.childScope is UiSurface) } ?: root
        cameraTurn.cancel()
        if (!preview.viewport.frameBounds(node, world = stageCamera)) {
            preview.focus(node.worldTransform.getTranslation())
        }
        needsFrame = false
        return true
    }

    private inner class EditorGizmoHost(
        private val address: SceneAddress,
        private val authored: SceneObject,
    ) : SceneGizmoHost, VfxDrivenLookup {
        private val attached get() = !authored.isRemoved && !authored.scene.isClosed && vfxDocument.node(address) === authored
        override val selectedNode: SceneObject?
            get() = if (attached) preview.node(address)?.takeUnless { it.isRemoved || it.scene.isClosed } else null

        private fun sourceFor(node: SceneObject): SceneObject? = when {
            node === authored -> authored.takeIf { attached }
            node === selectedNode -> authored
            else -> null
        }

        override val root get() = preview.previewRoot ?: this@SceneEditorState.root
        override val selectedComponentId: UUID? get() = this@SceneEditorState.selectedComponent
        override val showComponentHandles: Boolean get() = preview.showShape
        override fun poseOf(node: SceneObject): SceneObject = node

        override fun beginEdit() = beginGesture()

        override fun endEdit() = endGesture()
        override fun restoreEdit(restore: () -> Unit) = prefabDocument.history.rollback()

        override fun <T : Any> editComponent(node: SceneObject, componentId: UUID, next: T, mergeKey: String?) {
            val source = sourceFor(node) ?: return
            val change = when (next) {
                is ComponentConfig -> next
                is Component -> {
                    val shown = node.component(componentId) as? Component ?: return
                    val original = config(source, componentId) ?: return
                    val before = ComponentConfig.snapshot(shown)
                    val updated = ComponentConfig.snapshot(next)
                    ComponentFields.copy(updated, original, ComponentFields.changed(before, updated)) as? ComponentConfig ?: return
                }
                else -> return
            }
            editConfig(source, componentId, change, mergeKey)
        }

        override fun driven(node: SceneObject, componentId: UUID, fieldPath: String): VfxDrivenValue? =
            sourceFor(node)?.let { animations.drivenValue(it, componentId, fieldPath) }
    }

    private companion object {
        fun hasSimulatableComponents(node: SceneObject): Boolean {
            if (node.components.values.any { it.hasComponentType<VfxNodeSpec>() || it.hasComponentType<AnimatorComponent>() }) return true
            for (child in node.children) {
                if (hasSimulatableComponents(child)) return true
            }
            return false
        }
    }
}
