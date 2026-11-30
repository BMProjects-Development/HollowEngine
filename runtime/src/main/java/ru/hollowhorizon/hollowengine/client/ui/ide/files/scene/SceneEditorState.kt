package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.setValue
import ru.hollowhorizon.hollowengine.client.editor.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeVfxDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.*
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.SegmentLane
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TimelineEdits
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.PlaybackPick
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.PlaybackPreview
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.widgets.OrbitCameraTurn
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxProperty
import ru.hollowhorizon.hollowengine.common.vfx.keyString
import java.util.*

/**
 * Unified editor state for both `.prefab` and `.vfx` scenes: owns the offscreen preview camera,
 * tree selection/expansion, unified [GizmoSession], and contextual VFX timeline/playback state.
 */
internal class SceneEditorState(
    val prefabDocument: HollowIdePrefabDocument,
    val vfxDocument: HollowIdeVfxDocument,
    val isVfxFile: Boolean,
) : VfxInspectorState() {
    val root: SceneObject get() = prefabDocument.root
    val hasVfxTimeline: Boolean get() = isVfxFile || VfxBranch.clock(root) != null

    val preview = VfxPreviewState()
    val session = VfxTimelineSession(vfxDocument, preview).also { it.timeline.isPlaying = true }
    val playbackPreview = PlaybackPreview()
    var playbackPick by mutableStateOf<PlaybackPick?>(null)

    var selectedAddress by mutableStateOf<SceneAddress?>(null)
        private set
    var selectedComponent by mutableStateOf<UUID?>(null)
        private set
    var selectedLane by mutableStateOf<String?>(null)
        private set

    val expanded = mutableStateSetOf<String>()
    var rootExpanded by mutableStateOf(true)

    val gizmo = GizmoSession(GizmoProjector(), GizmoSnapping.MODEL)
    val cameraTurn = OrbitCameraTurn(preview)

    var viewportBounds = UiRect.Zero
    var keyMenu by mutableStateOf<UiRect?>(null)
    var pointerX = 0f
    var pointerY = 0f
    var readout by mutableStateOf<GizmoReadout?>(null)

    private var framedRoot: SceneObject? = null

    init {
        vfxDocument.onNodeEdit = { address, before, after ->
            if (hasVfxTimeline) session.recordNodeEdit(address, before, after)
        }
        preview.held = { address, property ->
            if (hasVfxTimeline) session.held(address, property) else null
        }
        preview.selectedNode = { selectedAddress?.let(::displayNode) }
        preview.viewport.selectedComponentId = { selectedComponent }
        preview.selection = {
            selectedAddress?.let { address ->
                displayNode(address)?.let { node -> Vec3f(node.worldTransform.getTranslation()) }
            }
        }
        session.playback.onPick = { pick -> playbackPick = pick }
        playbackPreview.onReset = {
            preview.data = playbackPreview.values
            preview.restart()
            session.timeline.followPlayhead(0f)
        }
    }

    /** Returns the [SceneGizmoHost] driving component handles for [selected], or null when nothing is selected. */
    fun gizmoHost(selected: SceneAddress?): SceneGizmoHost? {
        val address = selected ?: return null
        val node = vfxDocument.node(address) ?: return null
        return EditorGizmoHost(node)
    }

    fun beginGesture() {
        prefabDocument.history.begin()
        if (hasVfxTimeline) {
            session.timeline.beginHistoryTransaction(TimelineEdits.RECORD_KEYS)
        }
    }

    fun endGesture() {
        if (hasVfxTimeline) session.timeline.commitHistoryTransaction()
        prefabDocument.history.commit()
    }

    fun selectNode(address: SceneAddress?) {
        gizmo.settle()
        selectedAddress = address
        selectedComponent = null
        selectedLane = null
        playbackPick = null
        if (hasVfxTimeline) {
            session.select(address)
            session.timeline.clearSelection()
        }
    }

    fun selectComponent(address: SceneAddress, componentId: UUID) {
        gizmo.settle()
        selectedAddress = address
        selectedComponent = componentId
        selectedLane = null
        playbackPick = null
        if (hasVfxTimeline) {
            session.select(address)
            session.timeline.clearSelection()
        }
    }

    fun selectLane(id: String, lane: SegmentLane) {
        selectNode(null)
        selectedLane = id
        session.selectLane(lane)
    }

    fun revealNode(address: SceneAddress?) {
        if (address == null) rootExpanded = true else expanded.add(address.keyString())
    }

    fun focusProperty(address: SceneAddress, property: VfxProperty) = session.focus(address, property)

    private fun displayNode(address: SceneAddress): SceneObject? =
        (if (hasVfxTimeline) preview.node(address) else null) ?: vfxDocument.node(address)

    fun nodeEnabled(node: SceneObject): Boolean {
        if (hasVfxTimeline) {
            if (session.timeline.isRecording) return session.nodeEnabledAtPlayhead(node)
            preview.timelineTime
            preview.revision
            return preview.node(node.address)?.enabled ?: node.enabled
        }
        return node.enabled
    }

    fun setNodeEnabled(address: SceneAddress, enabled: Boolean): Boolean {
        if (vfxDocument.readOnly) return false
        val node = vfxDocument.node(address) ?: return false
        if (hasVfxTimeline && session.timeline.isRecording) {
            session.recordNodeEnabled(node, enabled)?.let { return it }
        }
        if (hasVfxTimeline && node.enabled == enabled) {
            val display = preview.node(address) ?: return false
            if (display.enabled == enabled) return false
            display.setEnabled(enabled)
            return true
        }
        return vfxDocument.setNodeEnabled(address, enabled)
    }

    fun frameIfNeeded() {
        if (isVfxFile || framedRoot === root) return
        if (preview.frameBounds(root)) framedRoot = root
    }

    private inner class EditorGizmoHost(
        override val selectedNode: SceneObject,
    ) : SceneGizmoHost, VfxDrivenLookup {
        override val root: SceneObject get() = this@SceneEditorState.root
        override val selectedComponentId: UUID? get() = this@SceneEditorState.selectedComponent
        override val showComponentHandles: Boolean get() = preview.showShape

        override fun beginEdit() = beginGesture()

        override fun endEdit() = endGesture()

        override fun <T : Any> editComponent(node: SceneObject, componentId: UUID, next: T, mergeKey: String?) {
            if (node.isRemoved) return
            if (hasVfxTimeline && next is VfxNodeSpec && VfxBranch.settingsBinding(node) == componentId) {
                vfxDocument.editNodeSpec(node.address, next)
                return
            }
            val encoded =
                SceneComponentData.encode(next, node.componentEnabled(componentId), syncOnly = false) ?: return
            prefabDocument.edit(
                SceneEdit.Component(
                    node.address,
                    componentId,
                    node.editComponentData(componentId, syncOnly = false),
                    encoded
                ),
                mergeKey = mergeKey,
            )
        }

        override fun driven(node: SceneObject, property: VfxProperty): VfxDrivenValue? {
            if (!hasVfxTimeline || node.isRemoved) return null
            return vfxDrivenLookup(vfxDocument, this@SceneEditorState, node.address)(property)
        }
    }
}
