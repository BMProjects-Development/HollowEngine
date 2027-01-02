package ru.hollowhorizon.hollowengine.client.ui.graph

import androidx.compose.runtime.*
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.style.UiPaint
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiKeyInput
import ru.hollowhorizon.hollowengine.client.ui.widgets.tooltipOnHover
import ru.hollowhorizon.hollowengine.common.utils.Color
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import ru.hollowhorizon.hollowengine.generated.Assets

const val GraphStylesheet = Assets.Hollowengine.Ui.Styles.GRAPH_ID

/** The colors the canvas draws itself; everything built out of nodes takes its look from [GraphStylesheet]. */
object GraphColors {
    val Grid = Color(1f, 1f, 1f, 0.04f)
    val Edge = Color(0.60f, 0.64f, 0.72f)
    val EdgeHover = Color(0.82f, 0.86f, 0.94f)
    val EdgeSelected = Color(0.37f, 0.62f, 0.98f)
    val Link = Color(0.37f, 0.62f, 0.98f)
}

/** Where the pointer is, in every space a handler of the graph may want it in. */
data class GraphPointer(
    val screenX: Float,
    val screenY: Float,
    val canvasX: Float,
    val canvasY: Float,
    val graphX: Float,
    val graphY: Float,
    val modifiers: Int = 0,
) {
    val control: Boolean get() = modifiers and GLFW.GLFW_MOD_CONTROL != 0
    val shift: Boolean get() = modifiers and GLFW.GLFW_MOD_SHIFT != 0
}

enum class GraphLinkStyle { WIRE, RIBBON }

/** A link of the graph as the canvas draws it under the nodes. [key] is what a click on it reports. */
data class GraphEdge(
    val key: Any,
    val curve: GraphCurve,
    val color: Color = GraphColors.Edge,
    val arrow: Boolean = false,
    val selected: Boolean = false,
    val dashed: Boolean = false,
    val style: GraphLinkStyle = GraphLinkStyle.WIRE,
)

/**
 * A link being dragged out and not yet dropped, in canvas space: a straight line, or [curve] when the
 * owner shapes it like the links it draws.
 */
data class GraphLinkPreview(
    val fromX: Float,
    val fromY: Float,
    val toX: Float,
    val toY: Float,
    val color: Color = GraphColors.Link,
    val curve: GraphCurve? = null,
    val style: GraphLinkStyle = GraphLinkStyle.WIRE,
)

/**
 * The backdrop of a group of nodes, in graph space: drawn under the links, so they stay readable over
 * it. Its title bar is a node of its own ([GraphGroupHeader]), since only that bar takes the pointer.
 */
data class GraphFrame(val rect: GraphRect, val color: Color)

/** A node as the minimap marks it, in graph space. */
data class GraphMiniMapItem(
    val rect: GraphRect,
    val color: Color,
    val tooltip: String? = null,
)

/**
 * A pannable, zoomable canvas for a node graph: a grid, the links between nodes, and the nodes.
 */
@Composable
fun GraphCanvas(
    id: String,
    view: GraphViewState,
    modifier: Modifier = Modifier,
    edges: List<GraphEdge> = emptyList(),
    link: GraphLinkPreview? = null,
    frames: List<GraphFrame> = emptyList(),
    minimap: List<GraphMiniMapItem> = emptyList(),
    onBackgroundClick: (GraphPointer) -> Unit = {},
    onEdgeClick: (Any) -> Unit = {},
    onEdgeDoubleClick: ((Any, GraphPointer) -> Unit)? = null,
    onContextMenu: (GraphPointer, edge: Any?) -> Unit = { _, _ -> },
    onRelease: () -> Unit = {},
    onSelectArea: ((area: GraphRect, modifiers: Int) -> Unit)? = null,
    onKey: (UiKeyInput) -> Boolean = { false },
    onPointer: (GraphPointer?) -> Unit = {},
    moving: Boolean = false,
    onMoveClick: (Boolean) -> Unit = {},
    overlay: @Composable () -> Unit = {},
    nodes: @Composable () -> Unit,
) {
    var canvas by remember { mutableStateOf(UiRect.Zero) }
    var hovered by remember { mutableStateOf<Any?>(null) }
    var marquee by remember { mutableStateOf<GraphRect?>(null) }
    val grabbedAt = remember { floatArrayOf(0f, 0f) }
    val selecting = remember { booleanArrayOf(false) }
    val moveClick = remember { booleanArrayOf(false) }
    val lastEdgeClick = remember { EdgeClick() }
    val zoom = view.zoom
    val panX = view.panX
    val panY = view.panY
    val canvasFrames = frames.map { GraphFrame(it.rect.toCanvas(view), it.color) }
    val cursor = LocalPointer.current
    LaunchedEffect(cursor, canvas, moving) {
        val x = cursor.x - canvas.x
        val y = cursor.y - canvas.y
        val inside = cursor.isKnown && x >= 0f && y >= 0f && x < canvas.width && y < canvas.height
        onPointer(if (inside || moving && cursor.isKnown) GraphPointer(
            cursor.x, cursor.y, x, y, view.toGraphX(x), view.toGraphY(y),
        ) else null)
    }

    LaunchedEffect(view) {
        var frameTime = 0L
        while (true) {
            withFrameNanos { time ->
                val previous = frameTime
                frameTime = time
                view.advance(time)
                val dt = if (previous == 0L) 0f else ((time - previous) / 1_000_000_000f).coerceIn(0f, 0.05f)
                view.drag?.advance(view, canvas.width, canvas.height, dt)
            }
        }
    }

    fun pointer(event: UiEvent) = GraphPointer(
        screenX = event.x,
        screenY = event.y,
        canvasX = event.localX,
        canvasY = event.localY,
        graphX = view.toGraphX(event.localX),
        graphY = view.toGraphY(event.localY),
        modifiers = event.modifiers,
    )

    fun edgeAt(x: Float, y: Float): Any? =
        GraphCurves.nearest(edges.map { it.key to it.curve }, x, y, EDGE_HIT_RADIUS)

    Box(
        id = id,
        tags = listOf("graph-canvas"),
        modifier = modifier
            .style(GraphStylesheet)
            .clip(true)
            .onPlaced { canvas = it }
            .input(hoverable = true, clickable = true, draggable = true)
            .let {
                if (moving) it.capturePointerButtons(GLFW.GLFW_MOUSE_BUTTON_MIDDLE, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_MOUSE_BUTTON_RIGHT)
                else it.capturePointerButtons(GLFW.GLFW_MOUSE_BUTTON_MIDDLE)
            }
            .onHover { event ->
                val edge = edgeAt(event.localX, event.localY)
                if (edge != hovered) hovered = edge
            }
            .onExit {
                hovered = null
            }
            .focus()
            .onKeyInput { input ->
                when {
                    onKey(input) -> input.consume()
                    HollowKeys.FRAME.matches(input) -> {
                        view.reset()
                        input.consume()
                    }
                }
            }
            .onScroll { event ->
                view.zoomBy(if (event.rawScrollY > 0f) ZOOM_STEP else 1f / ZOOM_STEP, event.localX, event.localY)
                event.consume()
            }
            .onPress { event ->
                if (!moving) moveClick[0] = false
                if (moving && event.button != GLFW.GLFW_MOUSE_BUTTON_MIDDLE) {
                    moveClick[0] = true
                    onPointer(pointer(event))
                    onMoveClick(event.button == GLFW.GLFW_MOUSE_BUTTON_LEFT)
                    event.consume()
                    return@onPress
                }
                grabbedAt[0] = event.localX
                grabbedAt[1] = event.localY
                selecting[0] = onSelectArea != null && event.button == GLFW.GLFW_MOUSE_BUTTON_LEFT
                if (!selecting[0]) view.grab(event.localX, event.localY)
                event.consume()
            }
            .onDrag { event ->
                val x = grabbedAt[0] + event.dragTotalX
                val y = grabbedAt[1] + event.dragTotalY
                if (selecting[0]) {
                    marquee = GraphRect.between(grabbedAt[0], grabbedAt[1], x, y)
                } else {
                    view.dragTo(x, y)
                }
                event.consume()
            }
            .onRelease { event ->
                if (moveClick[0]) {
                    event.consume()
                    return@onRelease
                }
                marquee?.let { area ->
                    marquee = null
                    val covered = GraphRect.between(
                        view.toGraphX(area.x), view.toGraphY(area.y),
                        view.toGraphX(area.x + area.width), view.toGraphY(area.y + area.height),
                    )
                    onSelectArea?.invoke(covered, event.modifiers)
                }
                selecting[0] = false
                if (!moving) onRelease()
                event.consume()
            }
            .onClick { event ->
                if (moveClick[0]) {
                    moveClick[0] = false
                    event.consume()
                    return@onClick
                }
                val edge = edgeAt(event.localX, event.localY)
                when {
                    event.button == GLFW.GLFW_MOUSE_BUTTON_RIGHT -> onContextMenu(pointer(event), edge)
                    edge != null && onEdgeDoubleClick != null && lastEdgeClick.repeats(edge) ->
                        onEdgeDoubleClick(edge, pointer(event))

                    edge != null -> onEdgeClick(edge)
                    else -> onBackgroundClick(pointer(event))
                }
                event.consume()
            },
    ) {
        // A layer of its own: what a node draws behind itself is not bounded by its clip, but its children are.
        Box(
            modifier = Modifier
                .position(0.px, 0.px)
                .size(100.percent, 100.percent)
                .inputTransparent()
                .drawBehind(GraphDrawKey(zoom, panX, panY, edges, link, hovered, frames)) {
                    drawGrid(zoom, panX, panY)
                    canvasFrames.forEach { drawFrame(it, zoom) }
                    edges.sortedBy { it.selected }.forEach { edge ->
                        val color = when {
                            edge.selected -> GraphColors.EdgeSelected
                            edge.key == hovered -> GraphColors.EdgeHover
                            else -> edge.color
                        }
                        drawCurve(edge.curve, zoom, color, edge.style, edge.arrow, edge.dashed)
                    }
                    link?.let { pending ->
                        val curve = pending.curve ?: GraphCurve(
                            floatArrayOf(pending.fromX, pending.fromY, pending.toX, pending.toY),
                        )
                        drawCurve(curve, zoom, pending.color, pending.style, arrow = false)
                    }
                },
        )

        Box(
            modifier = Modifier
                .position(0.px, 0.px)
                .size(100.percent, 100.percent)
                .pivot(0.px, 0.px)
                .translate(panX, panY)
                .scale(zoom)
                .transition(),
        ) {
            nodes()
        }

        marquee?.let { area ->
            Box(
                tags = listOf("graph-marquee"),
                modifier = Modifier.position(area.x.px, area.y.px).size(area.width.px, area.height.px).inputTransparent(),
            )
        }

        if (view.needsMinimap(minimap, canvas.width, canvas.height)) {
            Column(
                modifier = Modifier.size(100.percent, 100.percent).padding(8.px).inputTransparent()
                    .alignItems(horizontal = UiAlign.END, vertical = UiAlign.END),
            ) {
                GraphMiniMap(minimap) { x, y -> view.centerOn(x, y, canvas.width, canvas.height) }
            }
        }
        overlay()
    }
}

/** The overview only helps when there are nodes outside a sufficiently large viewport. */
internal fun GraphViewState.needsMinimap(items: List<GraphMiniMapItem>, width: Float, height: Float): Boolean {
    if (width < MINIMAP_WIDTH * 3 || height < MINIMAP_HEIGHT * 3) return false
    return items.any { (rect) ->
        toCanvasX(rect.x) < 0f || toCanvasY(rect.y) < 0f ||
            toCanvasX(rect.x + rect.width) > width || toCanvasY(rect.y + rect.height) > height
    }
}

/** A click on a node brings it to the middle of the canvas. */
@Composable
private fun GraphMiniMap(items: List<GraphMiniMapItem>, onJumpTo: (Float, Float) -> Unit) {
    val minX = items.minOf { it.rect.x }
    val maxX = items.maxOf { it.rect.x + it.rect.width }
    val minY = items.minOf { it.rect.y }
    val maxY = items.maxOf { it.rect.y + it.rect.height }
    val scale = minOf(
        (MINIMAP_WIDTH - 8f) / (maxX - minX).coerceAtLeast(1f),
        (MINIMAP_HEIGHT - 8f) / (maxY - minY).coerceAtLeast(1f),
    )

    Box(
        tags = listOf("graph-minimap"),
        modifier = Modifier.size(MINIMAP_WIDTH.px, MINIMAP_HEIGHT.px),
    ) {
        items.forEachIndexed { index, item ->
            Box(
                id = "graph-minimap-$index",
                tags = listOf("graph-minimap-mark"),
                modifier = Modifier
                    .position((4f + (item.rect.x - minX) * scale).px, (4f + (item.rect.y - minY) * scale).px)
                    .size((item.rect.width * scale).coerceAtLeast(4f).px, (item.rect.height * scale).coerceAtLeast(3f).px)
                    .background(item.color)
                    .input(hoverable = true, clickable = true)
                    .let { if (item.tooltip != null) it.tooltipOnHover(item.tooltip) else it }
                    .onPress { event ->
                        if (event.button == GLFW.GLFW_MOUSE_BUTTON_LEFT) onJumpTo(item.rect.centerX, item.rect.centerY)
                        event.consume()
                    },
            )
        }
    }
}

/** A line of the grid every [GRID_STEP] graph units, while they are far enough apart to be worth it. */
private fun UiCanvasDrawScope.drawGrid(zoom: Float, panX: Float, panY: Float) {
    val paint = UiPaint.Color(GraphColors.Grid)
    val step = GRID_STEP * zoom
    if (step < 4f) return

    var x = panX.mod(step)
    while (x < size.width) {
        drawRect(UiRect(x, 0f, 1f, size.height), paint)
        x += step
    }
    var y = panY.mod(step)
    while (y < size.height) {
        drawRect(UiRect(0f, y, size.width, 1f), paint)
        y += step
    }
}

/** Ribbons keep an outline at crossings and while selected. */
private fun UiCanvasDrawScope.drawCurve(
    curve: GraphCurve, zoom: Float, color: Color, style: GraphLinkStyle, arrow: Boolean, dashed: Boolean = false,
) {
    if (curve.pointCount < 2) return
    val paint = UiPaint.Color(color)
    val width = when (style) {
        GraphLinkStyle.WIRE -> (1.5f * zoom).coerceIn(1f, 3f)
        GraphLinkStyle.RIBBON -> (5.5f * zoom).coerceIn(3f, 10f)
    }
    val stroke = UiDrawStyle.Stroke(width)
    fun drawPart(part: GraphCurve) {
        if (style == GraphLinkStyle.RIBBON) {
            val border = UiPaint.Color(color.interpolate(Color.BLACK, 0.65f))
            drawShape(part.shape, part.bounds, border, UiDrawStyle.Stroke(width + 2f))
        }
        drawShape(part.shape, part.bounds, paint, stroke)
    }
    if (dashed) curve.dashes(DASH * zoom, GAP * zoom).forEach(::drawPart) else drawPart(curve)
    if (!arrow) return

    val points = curve.points
    val head = ARROW_SIZE * zoom
    val last = points.size - 2
    val angle = atan2(points[last + 1] - points[last - 1], points[last] - points[last - 2])
    val tipX = points[last]
    val tipY = points[last + 1]
    val barbs = floatArrayOf(
        tipX - head * cos(angle - ARROW_SPREAD), tipY - head * sin(angle - ARROW_SPREAD),
        tipX, tipY,
        tipX - head * cos(angle + ARROW_SPREAD), tipY - head * sin(angle + ARROW_SPREAD),
    )
    GraphCurve(barbs).let { drawShape(it.shape, it.bounds, paint, stroke) }
}

/** A frame fills its part of the canvas and outlines it. */
private fun UiCanvasDrawScope.drawFrame(frame: GraphFrame, zoom: Float) {
    val onCanvas = frame.rect
    val radius = FRAME_RADIUS * zoom
    drawRect(
        UiRect(onCanvas.x, onCanvas.y, onCanvas.width, onCanvas.height),
        UiPaint.Color(frame.color.mulAlpha(FRAME_FILL)),
        radius = radius,
        border = UiBorder(UiInsets.all(1.px), frame.color.mulAlpha(FRAME_OUTLINE), radius),
    )
}

/** When the last link was clicked, so a second click on it soon after reads as a double click. */
private class EdgeClick {
    private var key: Any? = null
    private var at = 0L

    fun repeats(edge: Any): Boolean {
        val now = System.currentTimeMillis()
        val repeated = edge == key && now - at <= DOUBLE_CLICK_MILLIS
        key = if (repeated) null else edge
        at = now
        return repeated
    }
}

private data class GraphDrawKey(
    val zoom: Float,
    val panX: Float,
    val panY: Float,
    val edges: List<GraphEdge>,
    val link: GraphLinkPreview?,
    val hovered: Any?,
    val frames: List<GraphFrame>,
)

const val FRAME_RADIUS = 8f
private const val FRAME_FILL = 0.12f
private const val FRAME_OUTLINE = 0.45f
private const val DOUBLE_CLICK_MILLIS = 400L

/** How far apart the lines of the grid are, in graph units. */
const val GRID_STEP = 32f

/** How big an arrowhead is at zoom 1; a link that ends in one stops this short of its node. */
const val ARROW_SIZE = 9f

private const val ARROW_SPREAD = 0.5f
private const val EDGE_HIT_RADIUS = 6f
private const val ZOOM_STEP = 1.18f
private const val MINIMAP_WIDTH = 120f
private const val MINIMAP_HEIGHT = 78f

/** The pieces of this curve a dashed line draws: [dash] long with [gap] between, measured along the curve. */
private fun GraphCurve.dashes(dash: Float, gap: Float): List<GraphCurve> {
    val pieces = ArrayList<GraphCurve>()
    val piece = ArrayList<Float>()
    var drawing = true
    var left = dash
    var x = points[0]
    var y = points[1]
    piece += x
    piece += y
    for (index in 1 until pointCount) {
        val toX = points[index * 2]
        val toY = points[index * 2 + 1]
        var length = hypot(toX - x, toY - y)
        while (length > 0f) {
            val step = minOf(left, length)
            val t = step / length
            x += (toX - x) * t
            y += (toY - y) * t
            length -= step
            left -= step
            if (drawing) {
                piece += x
                piece += y
            }
            if (left <= 0f) {
                if (drawing && piece.size >= 4) pieces += GraphCurve(piece.toFloatArray())
                piece.clear()
                drawing = !drawing
                left = if (drawing) dash else gap
                if (drawing) {
                    piece += x
                    piece += y
                }
            }
        }
    }
    if (drawing && piece.size >= 4) pieces += GraphCurve(piece.toFloatArray())
    return pieces
}

private const val DASH = 6f
private const val GAP = 4f
