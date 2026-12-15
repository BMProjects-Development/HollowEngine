package ru.hollowhorizon.hollowengine.client.ui.scene

import androidx.compose.runtime.*
import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.panels.SceneUiImages
import ru.hollowhorizon.hollowengine.client.ui.render.isSliced
import ru.hollowhorizon.hollowengine.client.ui.style.UiProps
import ru.hollowhorizon.hollowengine.client.ui.style.UiImageFit
import ru.hollowhorizon.hollowengine.client.ui.text.UiFontResources
import ru.hollowhorizon.hollowengine.client.ui.widgets.Button
import ru.hollowhorizon.hollowengine.client.ui.widgets.SceneViewportState
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.ui.UiDefinitionRegistry
import ru.hollowhorizon.hollowengine.common.ui.UiPanelScope
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import kotlin.math.max
import kotlin.math.min

@Composable
internal fun SurfaceContent(
    id: String,
    source: UiSurface,
    layer: Int,
    interactive: Boolean,
    children: List<PresentedNode>,
    placement: HudPlacementFrame,
) {
    val viewport = placement.rect ?: LocalUiViewport.current
    var outer = Modifier.style("hollowengine:ui/styles/scene-ui.hss").layer(layer).clip().opacity(placement.opacity)
    outer = if (placement.rect == null) outer.size(100.percent, 100.percent)
    else outer.size(viewport.width.px, viewport.height.px)
        .position(viewport.x.px, viewport.y.px)
    if (!interactive) outer = outer then PassiveSubtree
    source.theme?.takeIf { it.isNotBlank() }?.let { outer = outer.style(it) }
    source.stylesheet?.takeIf { it.isNotBlank() }?.let { outer = outer.style(it) }
    val fixed = source.resolution
    val width = fixed?.width?.toFloat() ?: viewport.width
    val height = fixed?.height?.toFloat() ?: viewport.height
    if (width <= 0f || height <= 0f || viewport.width <= 0f || viewport.height <= 0f) return
    var inner = Modifier.size(width.px, height.px)
    if (fixed != null) {
        val x = viewport.width / width
        val y = viewport.height / height
        val scale = when (source.fit) {
            UiImageFit.CONTAIN -> min(x, y)
            UiImageFit.COVER -> max(x, y)
            UiImageFit.NONE -> 1f
            else -> null
        }
        val sx = scale ?: x
        val sy = scale ?: y
        inner = inner.pivot(UiTransformPivot.TopLeft).scenePose(
            UiTransform(
                translate = UiVec3((viewport.width - width * sx) / 2f, (viewport.height - height * sy) / 2f),
                scale = UiVec3(sx, sy, 1f),
            )
        )
    }
    source.background?.let { inner = inner.background(it) }
    Box(id, modifier = outer) {
        CompositionLocalProvider(
            LocalUiViewport provides UiRect(0f, 0f, width, height),
            LocalOverlayManager provides remember { OverlayManager() },
        ) {
            Box(id = "$id/content", modifier = inner.clip()) {
                WidgetChildren(children)
                OverlayHost()
            }
        }
    }
}

@Composable
private fun WidgetChildren(children: List<PresentedNode>) {
    for (node in children) key(node.id) { WidgetContent(node) }
}

@Composable
private fun sceneText(value: String, translate: Boolean): String =
    if (translate) remember(value, UiFontResources.generation) { value.lang } else value

@Composable
private fun WidgetContent(node: PresentedNode) {
    val frame = node.frame ?: return
    val id = node.id
    val tags = frame.tags
    val click = frame.click
    var modifier = node.pose?.let(frame.modifier::scenePose) ?: frame.modifier
    node.anchor?.let { modifier = modifier.anchor(it) }
    frame.scroll?.let { modifier = modifier.scrollable(it.vertical, it.horizontal) }
    if (click != null && frame.widget is UiButton) {
        modifier = modifier.onKeyInput { event ->
            when (event.key) {
                GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER, GLFW.GLFW_KEY_SPACE -> {
                    if (!event.repeat) click()
                    event.consume()
                }
            }
        }
    }
    if (click != null && frame.widget !is UiButton) {
        modifier = modifier.input(hoverable = true, clickable = true).onClick {
            if (it.button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                it.consume()
                click()
            }
        }
    }
    when (val widget = frame.widget) {
        is UiBox -> Box(id, tags, modifier) { WidgetChildren(node.children) }
        is UiRow -> Row(id, tags, modifier) { WidgetChildren(node.children) }
        is UiColumn -> Column(id, tags, modifier) { WidgetChildren(node.children) }
        is UiInlineFlow -> Layout(
            content = { WidgetChildren(node.children) },
            modifier = modifier, id = id, tags = tags, measurePolicy = UiMeasurePolicies.InlineFlow,
        )
        is UiText -> {
            val value = sceneText(widget.text, widget.translate)
            if (widget.formatted) FormattedText(value, id, tags, modifier)
            else Text(value, id, tags, modifier)
        }
        is UiImage -> {
            val slice = widget.slice
            if (slice != null && widget.fit.isSliced) modifier = modifier.authoredProperty(UiProps.ImageSlice, slice)
            Image(widget.texture.ifBlank { SceneUiImages.missing.toString() }, id, tags, modifier.imageFit(widget.fit))
        }
        is UiButton -> Button(
            label = sceneText(widget.label, widget.translate),
            id = id, tags = tags + "scene-button", modifier = modifier, enabled = click != null,
        ) { click?.invoke() }
        is UiScriptPanel -> frame.panel?.Content(id, tags, modifier)
        is UiSceneView -> frame.viewport?.Content(id, tags, modifier)
    }
}

/** Only the deferred GL draw reads the live scene. Each presentation owns its render target. */
internal class SceneViewportContent(private val instance: ClientUiSceneView?, private val view: UiSceneView) {
    @Composable
    fun Content(id: String, tags: List<String>, modifier: Modifier) {
        if (instance == null || view.source?.location.isNullOrBlank()) {
            Box(id, tags, modifier)
            return
        }
        val viewport = remember { SceneViewportState() }
        DisposableEffect(viewport) {
            onDispose { RenderSystem.recordRenderCall { viewport.close() } }
        }
        Box(id, tags, modifier.drawBehind(key = this) {
            viewport.drawScene(this, local = view) { instance.prepare(view, aspect = viewport.viewportWidth / viewport.viewportHeight) }
        })
    }
}

internal class ScriptPanelContent(
    panel: String,
    private val owner: Entity?,
    private val host: SceneUiHost,
    private val dispatch: (CompoundTag) -> Unit,
) {
    private val location = ResourceLocation.tryParse(panel)

    @Composable
    fun Content(id: String, tags: List<String>, modifier: Modifier) {
        val definition = location?.let(UiDefinitionRegistry::panel) ?: return
        val send = rememberUpdatedState(dispatch)
        val scope = remember(owner) { PanelScope(owner, send) }
        val input = modifier.input(hoverable = true).onEnter { scope.isHovered = true }.onExit { scope.isHovered = false }
        Box(id, tags, input) {
            UiInputScope(id) {
                key(definition) {
                    if (definition.rebuildEveryFrame) {
                        CompositionLocalProvider(LocalUiFrameTimeNanos provides host.nowNanos) {
                            definition.content(scope)
                        }
                    } else definition.content(scope)
                }
            }
        }
    }

    private class PanelScope(
        override val entityOrNull: Entity?,
        val dispatch: State<(CompoundTag) -> Unit>,
    ) : UiPanelScope {
        override val entity get() = requireNotNull(entityOrNull) { "This panel has no entity owner" }
        override var isHovered by mutableStateOf(false)
        override fun send(payload: CompoundTag) = dispatch.value(payload)
    }
}
