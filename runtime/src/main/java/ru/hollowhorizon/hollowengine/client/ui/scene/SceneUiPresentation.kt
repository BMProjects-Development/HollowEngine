package ru.hollowhorizon.hollowengine.client.ui.scene

import androidx.compose.runtime.*
import net.minecraft.nbt.CompoundTag
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.client.ui.Modifier
import ru.hollowhorizon.hollowengine.client.ui.backdropFilter
import ru.hollowhorizon.hollowengine.client.ui.filter
import ru.hollowhorizon.hollowengine.client.ui.UiTransform
import ru.hollowhorizon.hollowengine.client.ui.UiVec3
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.eulerDegreesXyz

/** State shared with composition contains only detached configuration and event callbacks. */
internal class WidgetFrame(
    val widget: UiWidget,
    val tags: List<String>,
    val modifier: Modifier,
    val scroll: UiScroll?,
    val click: (() -> Unit)?,
    val panel: ScriptPanelContent?,
)

internal class PresentedNode(val id: String, val subscription: AutoCloseable) {
    var frame by mutableStateOf<WidgetFrame?>(null)
    var pose by mutableStateOf<UiTransform?>(null)
    var children by mutableStateOf<List<PresentedNode>>(emptyList())
}

class SceneUiPresentation internal constructor(
    private val host: SceneUiHost,
    val id: String,
    internal val source: UiSurface,
    layer: Int,
    interactive: Boolean,
    private val onEvent: (SceneUiEvent) -> Unit,
) : AutoCloseable {
    private val root = requireNotNull(source.sceneObject)
    internal val rootId = "surface/${id.length}/$id"
    private val nodes = mutableMapOf<SceneObject, PresentedNode>()
    private var nextId = 0L
    private var rebuild = true
    private val changed = linkedSetOf<SceneObject>()
    private val moved = linkedSetOf<SceneObject>()
    private var surface by mutableStateOf<UiSurface?>(null)
    private var children by mutableStateOf<List<PresentedNode>>(emptyList())
    private var layer by mutableIntStateOf(layer)
    private var interactive by mutableStateOf(interactive)
    private var closed = false
    private val removal = root.onRemoval(::close)
    private val subscription = root.scene.onChanged.register { event ->
        val node = event.owner as? SceneObject ?: return@register
        if (closed) return@register
        when (event) {
            is SceneChangedEvent.Hierarchy -> {
                if (node !in nodes && !node.isInBranch(root) && !root.isInBranch(node)) return@register
                rebuild = true
            }
            is SceneChangedEvent.Component -> {
                if (node !== root && node !in nodes && !node.isInBranch(root)) return@register
                if (node === root && event.id == source.componentId &&
                    (event.change == ComponentChange.Removed || node.component(event.id) !== source)
                ) {
                    close()
                    return@register
                }
                if (event.change is ComponentChange.Properties) {
                    if (node === root && event.id != source.componentId) return@register
                    if (node !== root && node.component(event.id) !is UiWidget &&
                        node.component(event.id) !is UiWidgetModifier
                    ) return@register
                } else rebuild = true
                changed.add(node)
            }
            is SceneChangedEvent.Transform, is SceneChangedEvent.RemovedDefaults -> return@register
        }
        host.invalidate(this)
    }

    fun nodeId(node: SceneObject): String? = nodes[node]?.id

    internal fun configure(layer: Int, interactive: Boolean) {
        this.layer = layer
        if (this.interactive && !interactive) host.runtime.releaseSubtree(rootId)
        this.interactive = interactive
    }

    private fun available(): Boolean = !closed && root.isActive && root.isVisible &&
        root.component(source.componentId) === source && root.componentEnabled(source.componentId)

    internal fun publish() {
        if (closed) return
        if (rebuild) {
            val stale = nodes.keys.toMutableSet()
            fun visit(node: SceneObject): PresentedNode? {
                if (!node.isActive || !node.isVisible) return null
                val widget = node.componentOfType<UiWidget>() ?: return null
                if (!UiHierarchy.permitsActivation(node, widget)) return null
                stale.remove(node)
                val view = nodes.getOrPut(node) {
                    moved.add(node)
                    PresentedNode("$rootId/${nextId++}", node.onLocalPoseChanged {
                        moved.add(node)
                        host.invalidate(this)
                    })
                }
                if (view.frame == null || node in changed) view.frame = snapshot(node, widget)
                view.children = node.children.mapNotNull(::visit)
                return view
            }
            if (!available()) surface = null
            else if (surface == null || root in changed) surface = source.cloneConfig()
            children = if (surface != null) root.children.mapNotNull(::visit) else emptyList()
            stale.forEach { node ->
                val view = nodes.remove(node) ?: return@forEach
                host.runtime.releaseSubtree(view.id)
                view.subscription.close()
            }
            rebuild = false
        } else {
            for (node in changed) {
                if (node === root && available()) surface = source.cloneConfig()
                else nodes[node]?.frame = node.componentOfType<UiWidget>()?.let { snapshot(node, it) }
            }
        }
        for (node in moved) nodes[node]?.pose = poseOf(node)
        moved.clear()
        changed.clear()
    }

    private fun poseOf(node: SceneObject): UiTransform? {
        val pose = node.localTransform
        if (pose.translation == Vec3f.ZERO && pose.rotation == QuatF.IDENTITY && pose.scale == Vec3f.ONES) return null
        fun Vec3f.ui() = UiVec3(x, y, z)
        return UiTransform(pose.translation.ui(), pose.rotation.eulerDegreesXyz().ui(), pose.scale.ui())
    }

    private fun snapshot(node: SceneObject, widget: UiWidget): WidgetFrame {
        var modifier: Modifier = Modifier
        val effects = mutableListOf<UiFilter>()
        var scroll: UiScroll? = null
        var tags = emptyList<String>()
        var click: (() -> Unit)? = null
        for ((key, component) in node.components) {
            if (!node.componentEnabled(key)) continue
            when (component) {
                is UiStyleModifier -> modifier = SceneStyleModifiers.apply(component.cloneConfig(), modifier)
                is UiStyle -> tags = component.tags.toList()
                is UiFilter -> effects.add(component.cloneConfig())
                is UiScroll -> scroll = component.cloneConfig()
                is UiAction -> click = { activate(node, component) }
            }
        }
        if (effects.isNotEmpty()) {
            val (back, front) = effects.sortedBy { it.order }.partition { it.backdrop }
            if (front.isNotEmpty()) modifier = modifier.filter(*front.map { it.effect }.toTypedArray())
            if (back.isNotEmpty()) modifier = modifier.backdropFilter(*back.map { it.effect }.toTypedArray())
        }
        val panel = if (widget is UiScriptPanel) {
            ScriptPanelContent(widget.panel, node.scene.extensionOrNull<Entity>(), host) { payload ->
                if (canInteract(node) && node.component(widget.componentId) === widget)
                    onEvent(SceneUiEvent(id, node.address, widget.panel, payload))
            }
        } else null
        return WidgetFrame(widget.cloneConfig(), tags, modifier, scroll, click, panel)
    }

    private fun canInteract(node: SceneObject) = interactive && available() && node.isActive &&
        node.isVisible && node.isInBranch(root) && node in nodes && node.hasEnabledComponent<UiWidget>()

    private fun activate(node: SceneObject, action: UiAction) {
        if (!canInteract(node) || node.componentOfType<UiAction>() !== action) return
        if (action.action == SurfaceAction.EVENT) {
            onEvent(SceneUiEvent(id, node.address, action.event, CompoundTag()))
            return
        }
        val target = action.target ?: return
        if (target === root || !target.isInBranch(root) || target.componentOfType<UiWidget>(true) == null) return
        target.enabled = when (action.action) {
            SurfaceAction.SHOW -> true
            SurfaceAction.HIDE -> false
            SurfaceAction.TOGGLE -> !target.enabled
            SurfaceAction.EVENT -> return
        }
    }

    @Composable
    internal fun Content() {
        val current = surface ?: return
        SurfaceContent(rootId, current, layer, interactive, children)
    }

    override fun close() {
        if (closed) return
        closed = true
        subscription.close()
        removal.close()
        nodes.values.forEach { it.subscription.close() }
        nodes.clear()
        surface = null
        children = emptyList()
        changed.clear()
        moved.clear()
        host.remove(this)
    }
}
