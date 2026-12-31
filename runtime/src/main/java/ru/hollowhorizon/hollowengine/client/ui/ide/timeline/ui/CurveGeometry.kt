package ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui

import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ChannelCurve
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TimelineController
import ru.hollowhorizon.hollowengine.client.ui.shape.Shape
import ru.hollowhorizon.hollowengine.client.ui.shape.ShapePathScope
import ru.hollowhorizon.hollowengine.common.animation.AnimCurve
import ru.hollowhorizon.hollowengine.common.animation.CurveInterpolation

/** Clip before tessellation so a time-of-day curve cannot allocate tiles far outside a zoomed graph. */
internal class CurveGeometry(private val left: Float, private val right: Float, private val height: Float) {
    private val path = ShapePathScope()
    private var lastX = Float.NaN
    private var lastY = Float.NaN

    fun shape(): Shape? {
        if (lastX.isNaN()) return null
        val result = path.build()
        return Shape { result }
    }

    private fun start(x: Float, y: Float) {
        if (lastX != x || lastY != y) path.moveTo(x, y)
    }

    fun line(x: Float, y: Float, endX: Float, endY: Float) {
        if (maxOf(x, endX) < left || minOf(x, endX) > right ||
            maxOf(y, endY) < 0f || minOf(y, endY) > height) return
        val dx = endX - x
        val dy = endY - y
        var low = 0f
        var high = 1f
        if (dx != 0f) {
            val a = (left - x) / dx
            val b = (right - x) / dx
            low = maxOf(low, minOf(a, b))
            high = minOf(high, maxOf(a, b))
        }
        if (dy != 0f) {
            val a = -y / dy
            val b = (height - y) / dy
            low = maxOf(low, minOf(a, b))
            high = minOf(high, maxOf(a, b))
        }
        if (low >= high || dx == 0f && dy == 0f) return
        start((x + low * dx).coerceIn(left, right), (y + low * dy).coerceIn(0f, height))
        lastX = (x + high * dx).coerceIn(left, right)
        lastY = (y + high * dy).coerceIn(0f, height)
        path.lineTo(lastX, lastY)
    }

    /** The time handles are monotone. Split only pieces straddling a viewport edge. */
    private fun cubic(
        x0: Float, y0: Float, x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float, depth: Int = 0,
    ) {
        if (x3 < left || x0 > right) return
        val low = minOf(minOf(y0, y1), minOf(y2, y3))
        val high = maxOf(maxOf(y0, y1), maxOf(y2, y3))
        if (high < 0f || low > height) return
        if (x0 >= left && x3 <= right && low >= 0f && high <= height) {
            start(x0, y0)
            path.curveTo(x1, y1, x2, y2, x3, y3)
            lastX = x3
            lastY = y3
            return
        }
        if (depth >= 20 || high - low <= 0.25f || x3 - x0 <= 0.25f && y1 in minOf(y0, y3)..maxOf(y0, y3) &&
            y2 in minOf(y0, y3)..maxOf(y0, y3)) {
            line(x0, y0, x3, y3)
            return
        }
        val ax = (x0 + x1) / 2f
        val ay = (y0 + y1) / 2f
        val bx = (x1 + x2) / 2f
        val by = (y1 + y2) / 2f
        val cx = (x2 + x3) / 2f
        val cy = (y2 + y3) / 2f
        val dx = (ax + bx) / 2f
        val dy = (ay + by) / 2f
        val ex = (bx + cx) / 2f
        val ey = (by + cy) / 2f
        val mx = (dx + ex) / 2f
        val my = (dy + ey) / 2f
        cubic(x0, y0, ax, ay, dx, dy, mx, my, depth + 1)
        cubic(mx, my, ex, ey, cx, cy, x3, y3, depth + 1)
    }

    fun trace(controller: TimelineController, curve: ChannelCurve, pixels: Float, center: Float, span: Float) {
        val keys = curve.ordered()
        val scaleY = curvePixelsPerValue(span, height)
        for (i in 0 until keys.lastIndex) {
            val a = keys[i]
            val b = keys[i + 1]
            val x = controller.timeX(a.time, pixels)
            if (x > right) break
            val end = controller.timeX(b.time, pixels)
            if (end < left) continue
            val y = curveValueToY(a.value, center, span, height)
            val to = curveValueToY(b.value, center, span, height)
            when (a.interpolation) {
                CurveInterpolation.CONSTANT -> {
                    line(x, y, end, y)
                    line(end, y, end, to)
                }
                CurveInterpolation.LINEAR -> line(x, y, end, to)
                CurveInterpolation.BEZIER -> {
                    val out = curve.tangentsAt(keys, i).outgoing
                    val incoming = curve.tangentsAt(keys, i + 1).incoming
                    if (out.value == 0f && incoming.value == 0f && (y == to || out.time == 0f && incoming.time == 0f)) {
                        line(x, y, end, to)
                        continue
                    }
                    val forward = out.time.coerceAtLeast(0f)
                    val back = (-incoming.time).coerceAtLeast(0f)
                    val k = AnimCurve.tangentScale(b.time - a.time, forward, back)
                    cubic(x, y, x + forward * pixels * k, y - out.value * scaleY * k,
                        end - back * pixels * k, to - incoming.value * scaleY * k, end, to)
                }
            }
        }
    }
}
