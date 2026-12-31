package ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui

import androidx.compose.runtime.Composable
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.SegmentWaveform
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TimelineSegment
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.style.UiPaint
import ru.hollowhorizon.hollowengine.common.utils.Color
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

@Composable
internal fun SegmentWave(
    wave: SegmentWaveform, segment: TimelineSegment, width: Float, height: Float, pixels: Float,
    visibleTimes: ClosedFloatingPointRange<Float>, color: Color,
) {
    // Clip in segment-local pixels so scrolling changes the draw range without shifting the samples.
    val first = max(1, floor((visibleTimes.start - segment.start) * pixels).toInt())
    val last = minOf(width.toInt() - 1, ceil((visibleTimes.endInclusive - segment.start) * pixels).toInt())
    val area = height - 14f
    if (first >= last || area <= 0f || wave.peaks.isEmpty() || wave.duration <= 0) return
    val trim = segment.trimIn
    val rate = segment.speed / pixels
    Box(tags = listOf("timeline-waveform"), modifier = Modifier.position(first.px, 12.px).size((last - first).px, area.px).inputTransparent()
        .drawBehind(key = listOf(wave, trim, rate, first, last, color)) {
            val paint = UiPaint.Color(color)
            val scale = wave.peaks.size / wave.duration
            for (column in first until last) {
                val elapsed = wave.phase + column * rate
                val at = trim + (wave.period?.let { elapsed.mod(it) } ?: elapsed)
                val from = (at * scale).toInt()
                val to = minOf(wave.peaks.size, ceil((at + rate) * scale).toInt())
                var peak = 0f
                for (i in from until to) peak = max(peak, wave.peaks[i])
                val h = max(1f, area * sqrt(peak))
                drawRect(UiRect((column - first).toFloat(), (area - h) / 2f, 1f, h), paint)
            }
        })
}
