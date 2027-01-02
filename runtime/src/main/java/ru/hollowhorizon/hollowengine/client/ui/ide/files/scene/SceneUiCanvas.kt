package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.SceneWorldPreview
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.layout.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import com.mojang.blaze3d.systems.RenderSystem
import ru.hollowhorizon.hollowengine.client.ui.render.canvasPixelSize
import ru.hollowhorizon.hollowengine.client.ui.panels.UiPanelTexture
import ru.hollowhorizon.hollowengine.client.ui.shape.GenericShape
import ru.hollowhorizon.hollowengine.client.ui.style.*
import ru.hollowhorizon.hollowengine.client.ui.UiAlign
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.utils.Color
import kotlin.math.*
import ru.hollowhorizon.hollowengine.generated.Lang

internal fun surfaceText(key: String) = "hollowengine.gui.scene_ui.$key".lang

private const val Icons = "hollowengine:textures/gui/icons/"

@Composable
internal fun SceneSurfaceToolbar(ui: SceneUiWorkspace) {
    if (ui.surfaces.isEmpty()) return
    val viewport = LocalUiViewport.current
    SideEffect { ui.viewport = viewport }
    var open by remember(ui) { mutableStateOf(false) }
    Column {
        UiDropdown("surface-mode", surfaceText(ui.mode.name.lowercase()), open, { open = it },
            SurfaceMode.entries.filter { it != SurfaceMode.VIEW || ui.selectedView != null }.map { mode ->
                UiDropdownItem(surfaceText(mode.name.lowercase()), mark = UiMenuParts.radio(mode == ui.mode)) {
                    ui.switch(mode)
                }
            }, tags = listOf("surface-mode"))
        val message = if (ui.targeting) "targeting" else ui.warning
        if (message != null) Text(surfaceText(message), tags = listOf("surface-message"))
    }
}

@Composable
internal fun SurfaceViewControls(state: SceneEditorState) {
    val ui = state.ui
    val view = ui.current?.view ?: return
    val sizeLabel = surfaceText(if (view.aspect == null) "preview_size" else "preview_aspect")
    var sizing by remember { mutableStateOf(false) }
    var sources by remember { mutableStateOf(false) }
    val widget = state.selectedAddress?.let(state.vfxDocument::node)?.config<UiSceneView>()
    Column(modifier = Modifier.align(UiAlign.END, UiAlign.END).padding(5.px)) {
        if (sizing) Column(tags = listOf("surface-tools"), modifier = Modifier.size(206.px).align(horizontal = UiAlign.END)) {
            Text(sizeLabel, tags = listOf("insp-label"))
            ResolutionFields("preview", view.aspect ?: view.size, ratio = view.aspect != null) {
                ui.manual = it
                ui.fit()
            }
            Row(modifier = Modifier.gap(3.px)) {
                Button(Lang.Hollowengine.Gui.SceneUi.SOURCE.lang, "preview-source", active = !ui.viewportSize && ui.manual == null) {
                    ui.viewportSize = false
                    ui.manual = null
                    ui.fit()
                }
                Button(Lang.Hollowengine.Gui.SceneUi.VIEWPORT.lang, "preview-viewport", active = ui.viewportSize && ui.manual == null) {
                    ui.viewportSize = true
                    ui.manual = null
                    ui.fit()
                }
            }
        }
        Row(tags = listOf("surface-tools"), modifier = Modifier.align(horizontal = UiAlign.END)) {
            if (ui.surfaces.size > 1) UiDropdown(
                "surface-list", "", sources, { sources = it }, ui.surfaces.map {
                    UiDropdownItem(it.path.joinToString("/"), mark = UiMenuParts.radio(it == ui.address)) {
                        ui.switch(ui.mode, it)
                    }
                }, icon = Icons + "layers.svg",
            )
            Button("${view.size.width} × ${view.size.height}", "surface-size",
                active = sizing, tooltip = sizeLabel) { sizing = !sizing }
            if (ui.navigatesStage || ui.mode == SurfaceMode.UI && state.selectedAddress != null) {
                val label = Lang.Hollowengine.Gui.SceneUi.FOCUS.lang
                val hint = if (ui.navigatesStage) HollowKeys.VIEW_SELECTED.hint(label) else label
                IconButton(Icons + "zoom_in.svg", hint, "surface-focus", iconSize = 12f) { ui.focusSelected() }
            }
            if (ui.mode == SurfaceMode.UI) {
                if (widget != null && widget.refAddress("camera") == null) IconButton(Icons + "camera.svg", Lang.Hollowengine.Gui.SceneUi.ORBIT.lang, "view-orbit",
                    active = ui.orbit, iconSize = 12f) { ui.orbit = !ui.orbit }
                IconButton(Icons + "gizmo_scale.svg", Lang.Hollowengine.Gui.SceneUi.SCALING.lang, "surface-scale",
                    active = ui.scaling, iconSize = 12f) { ui.scaling = !ui.scaling }
                IconButton(Icons + "timeline/snap.svg", Lang.Hollowengine.Gui.SceneUi.SNAP.lang, "surface-snap",
                    active = ui.snapping, iconSize = 12f) { ui.snapping = !ui.snapping }
                IconButton(Icons + "checkerboard.svg", Lang.Hollowengine.Gui.SceneUi.CHECKER.lang, "surface-checker",
                    active = ui.checker, iconSize = 12f) { ui.checker = !ui.checker }
            }
            Button("${(view.scale * 100).roundToInt()}%", "surface-actual", tooltip = Lang.Hollowengine.Gui.SceneUi.ACTUAL.lang) { ui.actual() }
            IconButton(Icons + "timeline/frame.svg", Lang.Hollowengine.Gui.SceneUi.CONTROLS.lang, "surface-fit", iconSize = 12f) { ui.fit() }
        }
    }
}

/** Only touched from the render thread, including disposal. */
private class CanvasTexture {
    private var texture: UiPanelTexture? = null
    private var closed = false
    val id get() = texture?.textureId ?: 0

    fun render(image: EditorSurfaceFrame, scope: UiGlDrawScope) {
        if (closed) return
        val pixels = canvasPixelSize(scope.rect, scope.poseStack, RenderSystem.maxSupportedTextureSize()) ?: return
        val target = texture ?: UiPanelTexture(publish = false).also { texture = it }
        target.draw(image.frame, image.view.visibleWindow(scope.rect), pixels.first, pixels.second, null,
            layerPixelLimit = max(pixels.first, pixels.second))
    }

    fun close() {
        closed = true
        texture?.let(UiPanelTexture::retire)
        texture = null
    }
}

@Composable
internal fun SceneUiCanvas(state: SceneEditorState, world: SceneWorldPreview? = null) {
    val ui = state.ui
    val image = ui.current
    val stage = if (ui.showsStage) state.preview.previewRoot else null
    val live = stage != null && state.hasLivePreview
    SideEffect { world?.view?.bounds = image?.view?.renderBounds }
    val texture = remember(ui) { CanvasTexture() }
    DisposableEffect(texture) {
        onDispose { RenderSystem.recordRenderCall { texture.close() } }
    }
    val edit = ui.mode == SurfaceMode.UI
    val checker = edit && ui.checker
    val target = ui.pointer.takeIf { ui.targeting && it.x.isFinite() && it.y.isFinite() }
    val selected = state.selectedAddress
    val item = if (edit) image?.layouts?.get(selected) else null
    val parent = if (item != null && image != null) selected?.let(state.vfxDocument::node)?.let(image::parentOf) else null
    val handles = if (item != null && image != null && !state.prefabDocument.readOnly) ui.edits.handles(image) else emptyList()
    val point = image?.view?.local(ui.pointer.x, ui.pointer.y)
    val hit = if (edit && image != null && point != null && point.x.isFinite() && point.y.isFinite()) ui.pick(image, point) else null
    val hover = if (image != null && point != null && point.x.isFinite() && point.y.isFinite()) ui.handleAt(image, point, handles) else null
    val active = ui.gesture?.kind ?: hover
    val hovered = image?.layouts?.get(hit)?.takeUnless { it === image.parent }
    SideEffect { ui.hoverRadius.target = if (active == null) SurfaceKnob.RADIUS else 5.5f }
    val radius = ui.hoverRadius.value
    val shape = when (active) {
        SurfaceHandle.RESIZE, SurfaceHandle.TOP_LEFT, SurfaceHandle.SCALE -> UiCursorShape.RESIZE_NWSE
        SurfaceHandle.TOP_RIGHT, SurfaceHandle.BOTTOM_LEFT -> UiCursorShape.RESIZE_NESW
        SurfaceHandle.SLICE_LEFT, SurfaceHandle.SLICE_RIGHT, SurfaceHandle.LEFT, SurfaceHandle.WIDTH -> UiCursorShape.RESIZE_HORIZONTAL
        SurfaceHandle.SLICE_TOP, SurfaceHandle.SLICE_BOTTOM, SurfaceHandle.TOP, SurfaceHandle.HEIGHT -> UiCursorShape.RESIZE_VERTICAL
        SurfaceHandle.ROTATE, SurfaceHandle.TARGET, SurfaceHandle.PIVOT, SurfaceHandle.SELF -> UiCursorShape.CROSSHAIR
        else -> when {
            ui.targeting -> UiCursorShape.CROSSHAIR
            active != null || hovered != null -> UiCursorShape.MOVE
            else -> UiCursorShape.DEFAULT
        }
    }
    val guides = ui.gesture?.let { it.guideX to it.guideY }
    Box(
        id = "scene-surface-canvas",
        modifier = Modifier.size(100.percent, 100.percent).clip().focus().cursor(shape).input(hoverable = true, draggable = true)
            .onPlaced { ui.bounds = it }
            .onHover { ui.pointer = UiVec3(it.localX, it.localY) }
            .onExit { ui.pointer = UiVec3(Float.NaN, Float.NaN) }
            .onPress { ui.press(it); it.consume() }
            .onDrag { ui.drag(it); it.consume() }
            .onRelease { ui.release(it); it.consume() }
            .onScroll { ui.scroll(it); it.consume() }
            .onKeyInput {
                if (ui.navigatesStage && HollowKeys.VIEW_SELECTED.matches(it.key, it.modifiers)) {
                    ui.focusSelected()
                    it.consume()
                } else if (edit && state.branchShortcut(it.key, it.modifiers, it.repeat)) {
                    it.consume()
                } else if (edit && it.key == GLFW.GLFW_KEY_F && it.modifiers == 0) {
                    ui.focusSelected()
                    it.consume()
                }
                if (!edit && !ui.navigatesStage && ui.runtime?.keyPressed(it.key, it.scanCode, it.modifiers, it.repeat) == true) it.consume()
            }
            .onCharTyped {
                if (!edit && !ui.navigatesStage && ui.runtime?.charTyped(it.codePoint.toChar(), it.modifiers) == true) it.consume()
            }
            .draw(key = listOf(image, stage, world, live, selected, handles, checker, target, active, hovered, guides, radius)) {
                if (image == null) return@draw
                val view = image.view
                if (checker) drawCheckerboard(view.rect, 12f, gridLight, gridDark)
                else if (stage != null) {
                    state.preview.viewport.drawScene(
                        this, externalVfxUpdate = live, world = world, guides = false,
                        renderBounds = view.renderBounds, destination = view.rect,
                    ) { stage }
                }
                drawGl { texture.render(image, this) }
                drawTexture(bounds, { texture.id }, UiTextureAlpha.PREMULTIPLIED, flipY = true)
                if (edit) {
                    if (hovered != null && hovered !== item) outline(hovered, view, emptyList(), null, null, hoverPaint)
                    if (item != null && item !== image.parent) {
                        if (parent != null && (hovered === item || active != null)) boxModel(item, parent.content, view)
                        outline(item, view, handles, target, active, selectedPaint, radius)
                    }
                    guides?.first?.let { snapGuide(view, it, horizontal = true) }
                    guides?.second?.let { snapGuide(view, it, horizontal = false) }
                }
            },
    )
    val draft = ui.textEdit
    if (edit && draft != null && item != null && image != null) key(draft) {
        val focus = LocalUiFocusRequester.current
        val rect = item.shownRect()
        val view = image.view
        val point = view.canvas(UiVec3(rect.x, rect.y))
        val width = (rect.width * view.scale).coerceAtLeast(128f).coerceAtMost(ui.bounds.width)
        val height = if (draft.multiline) (rect.height * view.scale).coerceIn(30f, 100f) else 24f
        val x = point.x.coerceIn(0f, (ui.bounds.width - width).coerceAtLeast(0f))
        val below = point.y + rect.height * view.scale + 5f
        val top = if (below + height <= ui.bounds.height) below else point.y - height - 5f
        val y = top.coerceIn(0f, (ui.bounds.height - height).coerceAtLeast(0f))
        val id = "canvas-edit-$selected"
        LaunchedEffect(id) { focus.request(id) }
        TextField(state = draft, id = id, tags = listOf("surface-text-edit"), fontSize = 10f, textShadow = null,
            mode = if (draft.multiline) UiTextFieldMode.MULTI_LINE else UiTextFieldMode.SINGLE_LINE,
            modifier = Modifier.position(x.px, y.px).size(width.px, height.px).onUnfocus {
                if (ui.textEdit === draft) ui.finishText(true)
            }.onKeyInput(priority = 100) { event ->
                when {
                    event.key == GLFW.GLFW_KEY_ESCAPE -> ui.finishText(false)
                    event.key == GLFW.GLFW_KEY_ENTER && event.modifiers and GLFW.GLFW_MOD_SHIFT == 0 -> ui.finishText(true)
                    else -> return@onKeyInput
                }
                event.consume()
            })
    }
}

private val gridLight = Color(0.22f, 0.23f, 0.25f, 1f)
private val gridDark = Color(0.16f, 0.17f, 0.19f, 1f)
private val hoverPaint = UiPaint.Color(Color(0.61f, 0.82f, 1f, 0.8f))
private val selectedPaint = UiPaint.Color(Color(0.24f, 0.78f, 1f, 1f))
private val anchorPaint = UiPaint.Color(Color(1f, 0.71f, 0.23f, 1f))
private val pivotPaint = UiPaint.Color(Color(0.43f, 0.95f, 0.57f, 1f))
private val spacingPaint = UiPaint.Color(Color(1f, 0.46f, 0.78f, 1f))

private fun UiCanvasDrawScope.snapGuide(view: SurfaceView, snap: AxisSnap, horizontal: Boolean) {
    val origin = if (horizontal) view.x else view.y
    val cross = (if (horizontal) view.y else view.x) + snap.cross * view.scale
    fun bar(start: Float, y: Float, length: Float, width: Float, paint: UiPaint) {
        drawRect(if (horizontal) UiRect(start, y, length, width) else UiRect(y, start, width, length), paint)
    }
    snap.line?.let { bar(origin + it * view.scale, 0f, 1f, if (horizontal) size.height else size.width, anchorPaint) }
    for (gap in snap.gaps) {
        val start = origin + gap.start * view.scale
        val end = origin + gap.end * view.scale
        bar(start, cross - 0.5f, end - start, 1f, spacingPaint)
        bar(start - 0.5f, cross - 3f, 1f, 6f, spacingPaint)
        bar(end - 0.5f, cross - 3f, 1f, 6f, spacingPaint)
    }
}

private fun UiCanvasDrawScope.outline(
    item: UiLayoutNode, view: SurfaceView, handles: List<SurfaceKnob>, cursor: UiVec3?, active: SurfaceHandle?, color: UiPaint,
    radius: Float = SurfaceKnob.RADIUS,
) {
    fun line(a: UiVec3, b: UiVec3, paint: UiPaint) {
        drawShape(GenericShape { moveTo(a.x, a.y); lineTo(b.x, b.y) }, bounds, paint, UiDrawStyle.Stroke(1.5f))
    }
    val corners = item.corners().map(view::canvas)
    if (corners.size == 4) for (i in corners.indices) line(corners[i], corners[(i + 1) % 4], color)
    val rotate = handles.find { it.kind == SurfaceHandle.ROTATE }
    if (rotate != null) item.inputTransform.project(item.rect.width / 2f, 0f)?.let {
        line(view.canvas(it), view.canvas(rotate.point), color)
    }
    val self = handles.find { it.kind == SurfaceHandle.SELF }
    val target = cursor ?: handles.find { it.kind == SurfaceHandle.TARGET }?.point?.let(view::canvas)
    if (self != null && target != null) line(view.canvas(self.point), target, anchorPaint)
    for ((kind, point, guide, sizeScale) in handles) {
        guide?.let { (a, b) -> line(view.canvas(a), view.canvas(b), anchorPaint) }
        val p = view.canvas(point)
        val paint = when (kind) {
            SurfaceHandle.SELF, SurfaceHandle.TARGET -> anchorPaint
            SurfaceHandle.PIVOT -> pivotPaint
            else -> if (kind.slice) anchorPaint else selectedPaint
        }
        val r = (if (kind == active) radius else SurfaceKnob.RADIUS) * sizeScale
        val square = kind.resize
        drawRect(UiRect(p.x - r, p.y - r, 2 * r, 2 * r), paint, if (square) 0f else r)
    }
}

internal val marginTint = Color(1f, 0.62f, 0.25f, 1f)
internal val borderTint = Color(1f, 0.86f, 0.31f, 1f)
internal val paddingTint = Color(0.35f, 0.92f, 0.52f, 1f)

private fun UiCanvasDrawScope.boxModel(item: UiLayoutNode, parent: UiRect, view: SurfaceView) {
    val rect = item.rect
    val style = item.node.resolvedSnapshot
    val margin = item.marginIn(parent)
    val border = style.border.width.resolve(rect.width, rect.height)
    val frame = UiRect(0f, 0f, rect.width, rect.height)
    fun band(outer: UiRect, inner: UiRect, color: Color) {
        if (outer == inner) return
        fun strip(x: Float, y: Float, w: Float, h: Float) {
            if (w <= 0f || h <= 0f) return
            fun point(a: Float, b: Float) = item.inputTransform.project(a, b)?.let(view::canvas)
            val a = point(x, y) ?: return
            val b = point(x + w, y) ?: return
            val c = point(x + w, y + h) ?: return
            val d = point(x, y + h) ?: return
            drawShape(GenericShape {
                moveTo(a.x, a.y)
                lineTo(b.x, b.y)
                lineTo(c.x, c.y)
                lineTo(d.x, d.y)
                close()
            }, bounds, UiPaint.Color(color))
        }
        strip(outer.x, outer.y, outer.width, inner.y - outer.y)
        strip(outer.x, inner.y + inner.height, outer.width, outer.y + outer.height - inner.y - inner.height)
        strip(outer.x, inner.y, inner.x - outer.x, inner.height)
        strip(inner.x + inner.width, inner.y, outer.x + outer.width - inner.x - inner.width, inner.height)
    }
    val inside = UiRect(border.left, border.top, rect.width - border.horizontal, rect.height - border.vertical)
    val content = item.content.copy(x = item.content.x - rect.x, y = item.content.y - rect.y)
    band(UiRect(-margin.left, -margin.top, rect.width + margin.horizontal, rect.height + margin.vertical),
        frame, marginTint.copy(a = 0.36f))
    band(frame, inside, borderTint.copy(a = 0.42f))
    band(inside, content, paddingTint.copy(a = 0.32f))
}
