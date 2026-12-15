package ru.hollowhorizon.hollowengine.client.ui.widgets

import ru.hollowhorizon.hollowengine.client.ui.Modifier
import ru.hollowhorizon.hollowengine.client.ui.UiCanvasDrawScope
import ru.hollowhorizon.hollowengine.client.ui.UiColor
import ru.hollowhorizon.hollowengine.client.ui.drawBehind
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.style.UiPaint
import kotlin.math.ceil
import kotlin.math.max

fun Modifier.checkerboard(
    cellSize: Float = 8f,
    light: UiColor = CheckerLight,
    dark: UiColor = CheckerDark,
): Modifier = drawBehind(CheckerboardKey(cellSize, light, dark)) {
    drawCheckerboard(bounds, cellSize, light, dark)
}

/** Index cells from the original grid origin, even when panned or fractionally scaled. */
internal fun UiCanvasDrawScope.drawCheckerboard(area: UiRect, cellSize: Float, light: UiColor, dark: UiColor) {
    val left = max(0f, area.x)
    val top = max(0f, area.y)
    val right = minOf(size.width, area.x + area.width)
    val bottom = minOf(size.height, area.y + area.height)
    if (left >= right || top >= bottom) return
    val cell = max(cellSize.coerceAtLeast(1f), max(right - left, bottom - top) / MaxCellsPerAxis)
    val firstColumn = ((left - area.x) / cell).toInt()
    val firstRow = ((top - area.y) / cell).toInt()
    val columns = ceil((right - area.x) / cell).toInt()
    val rows = ceil((bottom - area.y) / cell).toInt()
    drawRect(UiRect(left, top, right - left, bottom - top), UiPaint.Color(light))
    val paint = UiPaint.Color(dark)
    for (row in firstRow until rows) {
        val y = area.y + row * cell
        val y0 = max(y, top)
        for (column in firstColumn + ((row + firstColumn) and 1) until columns step 2) {
            val x = area.x + column * cell
            val x0 = max(x, left)
            drawRect(UiRect(x0, y0, minOf(right, x + cell) - x0, minOf(bottom, y + cell) - y0), paint)
        }
    }
}

private data class CheckerboardKey(
    val cellSize: Float,
    val light: UiColor,
    val dark: UiColor,
)

private const val MaxCellsPerAxis = 128f
private val CheckerLight = UiColor(0.72f, 0.74f, 0.78f, 1f)
private val CheckerDark = UiColor(0.48f, 0.5f, 0.55f, 1f)
