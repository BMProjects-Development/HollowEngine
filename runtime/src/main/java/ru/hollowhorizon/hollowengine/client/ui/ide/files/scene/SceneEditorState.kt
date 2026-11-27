package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.setValue
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeVfxDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.*
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.SegmentLane
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TimelineEdits
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.PlaybackPick
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.PlaybackPreview
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.widgets.OrbitCameraTurn
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxProperty
import ru.hollowhorizon.hollowengine.common.vfx.keyString
import java.util.*

/**
 * Unified editor state for both `.prefab` and `.vfx` scenes: owns the offscreen preview camera,
 * tree selection/expansion, gizmos, and contextual VFX timeline/playback state.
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

    val transformGizmo = VfxTransformGizmo()
    val cameraTurn = OrbitCameraTurn(preview)

    var viewportBounds = UiRect.Zero
    var keyMenu by mutableStateOf<UiRect?>(null)
    var pointerX = 0f
    var pointerY = 0f
    var drag: VfxGizmoHandle? = null
    var readout by mutableStateOf<VfxGizmoReadout?>(null)

    private var framedRoot: SceneObject? = null

    init {
        vfxDocument.onNodeEdit = { address, before, after ->
            if (hasVfxTimeline) session.recordNodeEdit(address, before, after)
        }
        preview.held = { address, property ->
            if (hasVfxTimeline) session.held(address, property) else null
        }
        preview.selectedNode = { selectedAddress?.let(vfxDocument::node) }
        preview.selection = {
            selectedAddress?.let { address ->
                if (hasVfxTimeline) {
                    preview.instance?.node(address)?.frame?.position
                } else {
                    vfxDocument.node(address)?.let { node -> Vec3f(node.worldTransform.getTranslation()) }
                }
            }
        }
        session.playback.onPick = { pick -> playbackPick = pick }
        playbackPreview.onReset = {
            preview.data = playbackPreview.values
            preview.restart()
            session.timeline.followPlayhead(0f)
        }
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
        transformGizmo.session.settle()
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
        transformGizmo.session.settle()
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

    fun frameIfNeeded() {
        if (isVfxFile || framedRoot === root) return
        if (preview.frameBounds(root)) framedRoot = root
    }
}
