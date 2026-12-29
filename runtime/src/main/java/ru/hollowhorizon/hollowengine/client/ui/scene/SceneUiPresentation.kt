package ru.hollowhorizon.hollowengine.client.ui.scene

import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.common.textures.availableTexture
import ru.hollowhorizon.hollowengine.common.textures.TextureContext
import androidx.compose.runtime.*
import net.minecraft.nbt.CompoundTag
import net.minecraft.client.Minecraft
import net.minecraft.resources.ResourceLocation
import java.util.UUID
import ru.hollowhorizon.hollowengine.common.ui.hud.HudLayerRegistry
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderTarget
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderType
import ru.hollowhorizon.hollowengine.client.textures.SceneTextures
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.SceneCameraImages
import ru.hollowhorizon.hollowengine.client.ui.layout.UiLayoutAnchor
import ru.hollowhorizon.hollowengine.client.ui.layout.UiLayoutNode
import ru.hollowhorizon.hollowengine.client.ui.panels.SceneImageRequest
import ru.hollowhorizon.hollowengine.client.ui.panels.SceneUiImages
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterEffect
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterChain
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterMask
import ru.hollowhorizon.hollowengine.client.ui.style.UiPaint
import ru.hollowhorizon.hollowengine.client.ui.style.UiProps
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.models.MaterialInstance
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
    private val contentId = "$rootId/content"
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
            is SceneChangedEvent.Hierarchy, is SceneChangedEvent.Activity -> {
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

    fun nodeId(node: SceneObject): String? = if (node === root) contentId else nodes[node]?.id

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

    internal val visible get() = (placement?.opacity ?: 0f) > 0f && available()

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
        var background: UiPaint? = null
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
                        background = UiPaint.Shader(paint.material.copy(clock = clock))
                    } else if (paint is UiPaint.Image && paint.provider != null) background = paint
                    else modifier = SceneStyleModifiers.apply(component.cloneConfig(), modifier)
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
        val listeners = node.scene.extensionOrNull<SceneWidgetInput>()
        if (listeners != null && listeners.clickable(node)) {
            val previous = click
            val token = listeners.remote(node)
            click = {
                if (canInteract(node) && node.component(widget.componentId) === widget) {
                    if (token != null && token == listeners.remote(node)) {
                        onEvent(SceneUiEvent(id, node.address, widgetClickAction(token), CompoundTag(), widget.componentId))
                    }
                    Minecraft.getInstance()?.player?.let { listeners.click(node, it) }
                    previous?.invoke()
                }
            }
        }
        if (listeners != null && listeners.hoverable(node)) {
            modifier = modifier.input(hoverable = true)
                .onEnter { if (canInteract(node)) listeners.hover(node, true) }
                .onExit { if (canInteract(node)) listeners.hover(node, false) }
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
        val cameraView = (widget as? UiSceneView)?.takeIf { it.refAddress("camera") != null }
        val viewport = if (copy is UiSceneView && cameraView == null) SceneViewportContent(widget as? ClientUiSceneView, copy) else null
        val image = copy as? UiImage
        if (cameraView == null && image == null && effects.isEmpty() && background == null) {
            images.remove(node)
            return WidgetFrame(copy, tags, modifier, scroll, click, panel, viewport)
        }
        val inputs = ImageInputs(node, image, cameraView, background, effects.sortedBy { it.order }) { texture, paint, filters ->
            val base = if (paint == null) modifier else modifier.background(paint)
            val style = filters.entries.fold(base) { result, (backdrop, chain) ->
                if (backdrop) result.backdropFilter(chain) else result.filter(chain)
            }
            val content = when {
                cameraView != null -> UiImage(texture.orEmpty())
                copy is UiImage && texture != null -> UiImage(texture, copy.fit, copy.slice)
                else -> copy
            }
            WidgetFrame(content, tags, style, scroll, click, panel, viewport)
        }
        if (inputs.dynamic) images[node] = inputs else images.remove(node)
        return inputs.frame
    }

    internal fun prepareImages(requests: MutableMap<String, () -> ResourceLocation?>?) {
        if (placement == null) return
        for ((node, inputs) in images) nodes[node]?.let { it.frame = inputs.resolve(host, requests, it.id, contentId) }
    }

    private class ImageInputs(
        val node: SceneObject,
        val image: UiImage?,
        val cameraView: UiSceneView?,
        val background: UiPaint?,
        val filters: List<UiFilter>,
        val create: (String?, UiPaint?, Map<Boolean, UiFilterChain>) -> WidgetFrame,
    ) {
        private val links = linkedMapOf<TextureSource.Output, CameraConsumer>()
        private val surfaces = linkedSetOf<SceneAddress>()
        private var catalog: Any? = null

        private fun collectInputs() {
            links.clear()
            surfaces.clear()
            fun include(shader: UiFilterEffect.Shader, legacy: Map<String, SceneAddress> = emptyMap()) {
                if (shader.providers.isEmpty() && legacy.isEmpty()) return
                val graph = ShaderMaterials.read(shader.name)?.takeIf { it.target == ShaderTarget.POST } ?: return
                fun required(key: String) = graph.property(key)?.type == ShaderType.TEXTURE &&
                        graph.usage.active(key, shader.arguments, shader.bindings.keys)
                val consumer = CameraConsumer.Material(shader.name)
                for ((key, link) in shader.providers) {
                    if (required(key) && links[link] != CameraConsumer.Image) links[link] = consumer
                }
                for ((key, address) in legacy) if (required(key)) surfaces.add(address)
            }
            image?.provider?.let { links[it] = CameraConsumer.Image }
            oldImage?.let(surfaces::add)
            (background as? UiPaint.Image)?.provider?.let { links[it] = CameraConsumer.Image }
            (background as? UiPaint.Shader)?.let { include(it.material) }
            for (filter in filters) {
                (filter.effect as? UiFilterEffect.Shader)?.let { include(it, filter.surfaces) }
                filter.mask?.provider?.let { links.putIfAbsent(it, CameraConsumer.Auxiliary) }
            }
        }

        private val oldImage = image?.takeIf { it.provider == null }?.refAddress("surface")
        private var localImage: String? = null
        val dynamic = cameraView != null || oldImage != null || image?.provider != null ||
                (background as? UiPaint.Image)?.provider != null ||
                (background as? UiPaint.Shader)?.material?.providers?.isNotEmpty() == true ||
                filters.any { it.surfaces.isNotEmpty() || it.mask?.provider != null ||
                        (it.effect as? UiFilterEffect.Shader)?.providers?.isNotEmpty() == true }
        private val textures = mutableMapOf<TextureSource.Output, String>()
        private val legacy = mutableMapOf<SceneAddress, String>()
        var frame = build()
            private set

        fun resolve(
            host: SceneUiHost, requests: MutableMap<String, () -> ResourceLocation?>?, nodeId: String, contentId: String,
        ): WidgetFrame {
            fun request(read: () -> ResourceLocation?): String {
                if (requests == null) return (read() ?: SceneUiImages.missing).toString()
                val slot = "hollowengine:ui_frame_image/${requests.size}"
                requests[slot] = read
                return slot
            }
            val context = object : TextureContext {
                override fun surface(surface: UiSurface) =
                    surface.resolution?.takeIf { it.valid() && surface.availableTo(node.scene) }?.let {
                        host.images(surface).image(SceneImageRequest(it))
                    }

                override fun camera(camera: SceneCamera) = SceneCameraImages.image(camera)

                override fun material(material: MaterialInstance, output: String) = SceneTextures.material(material, output)
            }
            fun cameraRequest(camera: SceneCamera?, consumer: CameraConsumer) =
                CameraImageRequest(camera, nodeId, contentId, host.editorPreview, context, consumer)
            var changed = catalog !== ShaderMaterials.programVersion
            if (changed) {
                catalog = ShaderMaterials.programVersion
                textures.clear()
                legacy.clear()
                collectInputs()
            }
            if (cameraView != null) {
                val camera = cameraView.localCamera()
                val next = if (camera != null) request(cameraRequest(camera, CameraConsumer.Auxiliary)) else null
                if (next != localImage) changed = true
                localImage = next
            }
            for ((link, consumer) in links) {
                val provider = link.resolve(node)
                val target = provider?.takeIf { it is Component && it.availableTexture(node.scene) }
                val location = when {
                    target is MaterialInstance && requests != null ->
                        request(MaterialImageRequest(node, link, nodeId, contentId))
                    provider is SceneCamera || (provider == null && consumer != CameraConsumer.Auxiliary) ->
                        request(cameraRequest(target as? SceneCamera, consumer))
                    else -> request {
                        target?.takeIf { it is Component && it.availableTexture(node.scene) }?.texture(link.output, context)
                    }
                }
                if (textures.put(link, location) != location) changed = true
            }
            for (address in surfaces) {
                val target = node.surfaceAt(address)
                val location = request { target?.let(context::surface) }
                if (legacy.put(address, location) != location) changed = true
            }
            if (changed) frame = build()
            return frame
        }

        private fun UiFilterEffect.Shader.resolved(overrides: Map<String, SceneAddress> = emptyMap()) =
            if (providers.isEmpty() && overrides.isEmpty()) this else copy(
                textures = textures + overrides.mapValues { legacy[it.value].orEmpty() } +
                    providers.mapValues { this@ImageInputs.textures[it.value].orEmpty() },
                providers = emptyMap(),
            )

        private fun UiFilterMask.resolve(): UiFilterMask {
            val source = provider ?: return this
            return copy(input = (input as UiFilterMask.Input.Image).copy(source = TextureSource.Asset(textures[source].orEmpty())))
        }

        private fun paint(): UiPaint? = when (background) {
            is UiPaint.Shader -> UiPaint.Shader(background.material.resolved())
            is UiPaint.Image -> UiPaint.Image(textures[background.provider].orEmpty())
            else -> background
        }

        private fun build() = create(localImage ?: image?.provider?.let(textures::get) ?: oldImage?.let(legacy::get),
            paint(), filters.groupBy { it.backdrop }.mapValues { (_, group) ->
                val effects = group.map { filter ->
                    val effect = filter.effect
                    if (effect is UiFilterEffect.Shader) effect.resolved(filter.surfaces) else effect
                }
                UiFilterChain(effects, if (group.any { it.mask != null }) group.map { it.mask?.resolve() } else emptyList())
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
