package ru.hollowhorizon.hollowengine.client.ui.scene

import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.client.ui.HollowUiFrame
import ru.hollowhorizon.hollowengine.client.ui.HollowUiSurface
import ru.hollowhorizon.hollowengine.client.ui.panels.SceneImageSource
import ru.hollowhorizon.hollowengine.client.ui.panels.SceneUiImages
import ru.hollowhorizon.hollowengine.client.ui.script.UiOverlaySession
import ru.hollowhorizon.hollowengine.common.events.ClientEvent
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.events.factory.EventHandler
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSurface
import java.util.UUID

/** Local event. The host decides whether it has a server route or an editor preview. */
data class SceneUiEvent(
    val presentation: String,
    val node: SceneAddress,
    val name: String,
    val payload: CompoundTag,
    val serverBinding: UUID? = null,
) : ClientEvent {
    companion object : EventHandler<SceneUiEvent>()
}

/** One viewport and HUD insertion point. Mounts and frame publication run on the client owner thread. */
class SceneUiHost(
    internal val images: (UiSurface) -> SceneImageSource,
    private val onEvent: (SceneUiEvent) -> Unit,
) : AutoCloseable {
    constructor(onEvent: (SceneUiEvent) -> Unit = {}) : this(SceneUiImages::source, onEvent)

    private val surface = HollowUiSurface()
    private val frameTime = mutableLongStateOf(0L)
    internal val nowNanos get() = frameTime.longValue
    val runtime get() = surface.runtime
    private val mounts = sortedMapOf<String, SceneUiPresentation>()
    private var content by mutableStateOf<List<SceneUiPresentation>>(emptyList())
    internal var sceneInput by mutableStateOf(true)
    private var overlays by mutableStateOf<List<UiOverlaySession>>(emptyList())
    private val dirty = linkedSetOf<SceneUiPresentation>()
    private var closed = false

    init {
        surface.setContent {
            for (mount in content) key(mount) { mount.Content() }
            for (overlay in overlays) key(overlay) { overlay.Content(this@SceneUiHost) }
        }
    }

    internal fun setOverlays(next: List<UiOverlaySession>) {
        for (old in overlays) if (old !in next) runtime.releaseSubtree(old.rootId)
        overlays = next
        runtime.closingRoots = next.filter { it.isClosing }.mapTo(hashSetOf()) { it.rootId }
    }

    /** Reusing an id with the same source updates the placement without losing remembered state. */
    fun show(id: String, source: UiSurface, layer: Int = 0, interactive: Boolean = false): SceneUiPresentation {
        check(!closed)
        require(id.isNotBlank())
        val owner = requireNotNull(source.sceneObject)
        require(owner.scene.context.side == LogicalSide.CLIENT && owner.component(source.componentId) === source)
        val current = mounts[id]
        if (current?.source === source) {
            current.configure(layer, interactive)
            return current
        }
        current?.close()
        val mount = SceneUiPresentation(this, id, source, layer, interactive, onEvent)
        mounts[id] = mount
        content = mounts.values.toList()
        invalidate(mount)
        return mount
    }

    internal fun invalidate(mount: SceneUiPresentation) {
        if (!closed && mounts[mount.id] === mount) dirty.add(mount)
    }

    internal fun remove(mount: SceneUiPresentation) {
        if (!mounts.remove(mount.id, mount)) return
        dirty.remove(mount)
        runtime.releaseSubtree(mount.rootId)
        if (!closed) content = mounts.values.toList()
    }

    fun frame(width: Float, height: Float, x: Float, y: Float, nowNanos: Long): HollowUiFrame {
        check(!closed)
        if (dirty.isNotEmpty()) {
            val updates = dirty.toList()
            dirty.clear()
            Snapshot.withMutableSnapshot { updates.forEach { it.publish() } }
        }
        for (mount in mounts.values) mount.prepareImages()
        frameTime.longValue = nowNanos
        val frame = surface.frame(width, height, x, y, nowNanos)
        for (overlay in overlays) overlay.exit.markDrawn()
        return frame
    }

    override fun close() {
        if (closed) return
        closed = true
        mounts.values.toList().forEach { it.close() }
        content = emptyList()
        setOverlays(emptyList())
        runtime.reset()
        surface.close()
    }
}
