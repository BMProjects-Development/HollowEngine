package ru.hollowhorizon.hollowengine.client.ui.scene

import androidx.compose.runtime.*
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import java.util.UUID
import ru.hollowhorizon.hollowengine.common.ui.hud.HudLayerRegistry
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiLayoutAnchor
import ru.hollowhorizon.hollowengine.client.ui.layout.UiLayoutNode
import ru.hollowhorizon.hollowengine.client.ui.panels.SceneImageRequest
import ru.hollowhorizon.hollowengine.client.ui.panels.SceneUiImages
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterEffect
import ru.hollowhorizon.hollowengine.client.ui.style.UiPaint
import ru.hollowhorizon.hollowengine.client.ui.style.UiProps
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
    val viewport: SceneViewportContent?,
)

internal class PresentedNode(val id: String, val subscription: AutoCloseable) {
    var frame by mutableStateOf<WidgetFrame?>(null)
    var pose by mutableStateOf<UiTransform?>(null)
    var anchor by mutableStateOf<UiLayoutAnchor?>(null)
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
    private val images = mutableMapOf<SceneObject, ImageInputs>()
    private var surface by mutableStateOf<UiSurface?>(null)
    private var children by mutableStateOf<List<PresentedNode>>(emptyList())
    private var layer by mutableIntStateOf(layer)
    private var interactive by mutableStateOf(interactive)
    private var placement by mutableStateOf<HudPlacementFrame?>(HudPlacementFrame())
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
                if (node === root && event.id == source.componentId && (event.change == ComponentChange.Removed || node.component(
                        event.id
                    ) !== source)
                ) {
                    close()
                    return@register
                }
                if (event.change is ComponentChange.Properties) {
                    if (node === root && event.id != source.componentId) return@register
                    if (node !== root && node.component(event.id) !is UiWidget && node.component(event.id) !is UiWidgetModifier) return@register
                } else rebuild = true
                changed.add(node)
            }

            is SceneChangedEvent.Transform, is SceneChangedEvent.RemovedDefaults -> return@register
        }
        host.invalidate(this)
    }

    fun nodeId(node: SceneObject): String? = if (node === root) "$rootId/content" else nodes[node]?.id

    /** Geometry from this presentation, including its surface fit, clipping and anchor diagnostics. */
    fun layoutOf(frame: HollowUiFrame, node: SceneObject): UiLayoutNode? {
        val widget = nodeId(node)?.let(frame::nodeByIdentifier) ?: return null
        return frame.layout.nodes[widget]
    }

    private var suppressed = emptySet<ResourceLocation>()
    private val suppressionOwner = "projection/${UUID.randomUUID()}"

    internal fun place(next: HudPlacementFrame?, hiddenLayers: Set<ResourceLocation> = emptySet()) {
        val requested = if (next != null && next.opacity > 0f) hiddenLayers else emptySet()
        if (suppressed !== requested && suppressed != requested) {
            for (layer in suppressed) if (layer !in requested) HudLayerRegistry.show(layer, suppressionOwner)
            for (layer in requested) if (layer !in suppressed) HudLayerRegistry.hide(layer, suppressionOwner)
            suppressed = requested
        }
        if (placement != null && next == null) host.runtime.releaseSubtree(rootId)
        placement = next
    }

    internal fun configure(layer: Int, interactive: Boolean) {
        this.layer = layer
        if (this.interactive && !interactive) host.runtime.releaseSubtree(rootId)
        this.interactive = interactive
    }

    private fun available(): Boolean =
        !closed && root.isActive && root.isVisible && root.component(source.componentId) === source && root.componentEnabled(
            source.componentId
        )

    internal fun publish() {
        if (closed) return
        if (rebuild) {
            val stale = nodes.keys.toMutableSet()
            fun visit(node: SceneObject): PresentedNode? {
                if (!node.isActive || !node.isVisible) return null
                val widget = node.componentOfType<UiWidget>() ?: return null
                if (!ComponentHierarchy.permitsActivation(node, widget)) return null
                stale.remove(node)
                val view = nodes.getOrPut(node) {
                    moved.add(node)
                    PresentedNode("$rootId/${nextId++}", node.onLocalPoseChanged {
                        moved.add(node)
                        host.invalidate(this)
                    })
                }
                if (view.frame == null || node in changed) view.frame = snapshot(node, widget)
                view.children = if (widget is UiContainer) node.children.mapNotNull(::visit) else emptyList()
                return view
            }
            if (!available()) surface = null
            else if (surface == null || root in changed) surface = source.cloneConfig()
            children = if (surface != null) root.children.mapNotNull(::visit) else emptyList()
            stale.forEach { node ->
                val view = nodes.remove(node) ?: return@forEach
                images.remove(node)
                host.runtime.releaseSubtree(view.id)
                view.subscription.close()
            }
            for ((node, view) in nodes) publishAnchor(node, view)
            rebuild = false
        } else {
            for (node in changed) {
                if (node === root && available()) surface = source.cloneConfig()
                else nodes[node]?.let { view ->
                    view.frame = node.componentOfType<UiWidget>()?.let { snapshot(node, it) }
                    publishAnchor(node, view)
                }
            }
        }
        for (node in moved) nodes[node]?.pose = poseOf(node)
        moved.clear()
        changed.clear()
    }

    private fun publishAnchor(node: SceneObject, view: PresentedNode) {
        view.anchor = node.componentOfType<UiAnchor>()?.let { anchor ->
            val target = if (anchor.refAddress("target") == null) node.parent else anchor.target
            val targetId = target?.let(::nodeId)
            UiLayoutAnchor(
                targetId, anchor.targetPoint, anchor.selfPoint,
                anchor.inheritPosition, anchor.inheritRotation, anchor.inheritScale,
            )
        }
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
                is UiInputTransparent -> modifier = modifier.inputTransparent()
                is UiBackground -> {
                    val paint = SceneStyleModifiers.read(component, UiProps.Background)
                    if (paint is UiPaint.Shader) {
                        val clock = node.componentSet.entry(key)?.clipClock
                        modifier = modifier.background(paint.material.copy(clock = clock))
                    } else modifier = SceneStyleModifiers.apply(component.cloneConfig(), modifier)
                }
                is UiStyleModifier -> modifier = SceneStyleModifiers.apply(component.cloneConfig(), modifier)
                is UiStyle -> tags = component.tags.toList()
                is UiFilter -> effects.add(component.cloneConfig<UiFilter>().apply {
                    val material = effect as? UiFilterEffect.Shader
                    if (material != null) effect = material.copy(clock = node.componentSet.entry(key)?.clipClock)
                })
                is UiScroll -> scroll = component.cloneConfig()
                is UiAction -> click = { activate(node, component) }
            }
        }
        val panel = if (widget is UiScriptPanel) {
            ScriptPanelContent(widget.panel, node.scene.extensionOrNull<Entity>(), host) { payload ->
                if (canInteract(node) && node.component(widget.componentId) === widget) onEvent(
                    SceneUiEvent(
                        id,
                        node.address,
                        widget.panel,
                        payload,
                        widget.componentId.takeIf { widget.server })
                )
            }
        } else null
        val copy = widget.cloneConfig()
        val viewport = if (copy is UiSceneView) SceneViewportContent(widget as? ClientUiSceneView, copy) else null
        val image = (copy as? UiImage)?.refAddress("surface")
        if (image == null && effects.isEmpty()) {
            images.remove(node)
            return WidgetFrame(copy, tags, modifier, scroll, click, panel, viewport)
        }
        val inputs = ImageInputs(node, image, effects.sortedBy { it.order }) { texture, filters ->
            val style = filters.entries.fold(modifier) { base, (backdrop, chain) ->
                if (backdrop) base.backdropFilter(*chain.toTypedArray()) else base.filter(*chain.toTypedArray())
            }
            val content = if (copy is UiImage && texture != null) UiImage(texture, copy.fit, copy.slice) else copy
            WidgetFrame(content, tags, style, scroll, click, panel, viewport)
        }
        if (inputs.dynamic) images[node] = inputs else images.remove(node)
        return inputs.frame
    }

    internal fun prepareImages() {
        if (placement == null) return
        for ((node, inputs) in images) nodes[node]?.frame = inputs.resolve(host)
    }

    private class ImageInputs(
        val node: SceneObject,
        val image: SceneAddress?,
        val filters: List<UiFilter>,
        val create: (String?, Map<Boolean, List<UiFilterEffect>>) -> WidgetFrame,
    ) {
        private val links = buildSet {
            image?.let(::add)
            for (filter in filters) addAll(filter.surfaces.values)
        }
        val dynamic get() = links.isNotEmpty()
        private val textures = mutableMapOf<SceneAddress, String>()
        var frame = build()
            private set

        fun resolve(host: SceneUiHost): WidgetFrame {
            var changed = false
            for (address in links) {
                val target = node.surfaceAt(address)?.takeIf { it.availableTo(node.scene) }
                val location = (target?.resolution?.takeIf { it.valid() }?.let {
                    host.images(target).image(SceneImageRequest(it))
                } ?: SceneUiImages.missing).toString()
                if (textures.put(address, location) != location) changed = true
            }
            if (changed) frame = build()
            return frame
        }

        private fun build() = create(image?.let(textures::get), filters.groupBy({ it.backdrop }) { filter ->
            val effect = filter.effect
            if (effect !is UiFilterEffect.Shader || filter.surfaces.isEmpty()) effect
            else effect.copy(textures = effect.textures + filter.surfaces.mapValues { textures[it.value].orEmpty() })
        })
    }

    private fun canInteract(node: SceneObject) =
        interactive && host.sceneInput && placement != null && available() && node.isActive && node.isVisible && node.isInBranch(root) && node in nodes && node.hasEnabledComponent<UiWidget>()

    private fun activate(node: SceneObject, action: UiAction) {
        if (!canInteract(node) || node.componentOfType<UiAction>() !== action) return
        if (action.action == SurfaceAction.EVENT) {
            onEvent(
                SceneUiEvent(
                    id,
                    node.address,
                    action.event,
                    CompoundTag(),
                    action.componentId.takeIf { action.server })
            )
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
        SurfaceContent(rootId, current, layer, interactive && host.sceneInput, children, placement ?: return)
    }

    override fun close() {
        if (closed) return
        closed = true
        place(null)
        subscription.close()
        removal.close()
        nodes.values.forEach { it.subscription.close() }
        nodes.clear()
        images.clear()
        surface = null
        children = emptyList()
        changed.clear()
        moved.clear()
        host.remove(this)
    }
}
