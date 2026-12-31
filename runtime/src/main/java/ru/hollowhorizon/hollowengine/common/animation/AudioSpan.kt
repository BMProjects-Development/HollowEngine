package ru.hollowhorizon.hollowengine.common.animation

import ru.hollowhorizon.hollowengine.common.models.AnimationPlayMode
import kotlin.math.floor
import kotlin.math.min

/** The interval actually traversed by playback, excluding its origin except on entry or wrap. */
internal data class AudioSpan(val from: Float, val to: Float, val entering: Boolean = false) {
    fun crosses(at: Float) = if (to < from)
        at >= to && (at < from || entering && at == from)
    else at <= to && (at > from || entering && at == from)

    fun nested(clip: AnimationClipPlacement, duration: Float, emit: (AudioSpan) -> Unit) {
        if (!duration.isFinite() || duration <= AnimationClipPlacement.DURATION_EPSILON ||
            clip.length <= AnimationClipPlacement.DURATION_EPSILON) return
        val reverse = to < from
        val low = maxOf(clip.start, minOf(from, to))
        val high = minOf(clip.end, maxOf(from, to))
        if (low > high) return
        val entry = if (reverse) high else low
        val landed = crosses(entry)
        if (low == high && !landed) return
        val start = clip.trimIn.coerceAtLeast(0f).toDouble()
        val rate = clip.safeSpeed.toDouble()
        val first = start + (low - clip.start) * rate
        val last = start + (high - clip.start) * rate
        val period = duration.toDouble()
        val loop = clip.playMode == AnimationPlayMode.Loop
        val ping = clip.playMode == AnimationPlayMode.PingPong
        if (!loop && !ping && first > period) return
        val begin = if (loop || ping) floor(first / period).toInt() else 0
        val finish = if (loop || ping) floor(last / period).toInt() else 0
        val cycles = if (reverse) finish downTo begin else begin..finish
        for (cycle in cycles) {
            val base = cycle * period
            val a = maxOf(0.0, first - base)
            val b = min(period, last - base)
            if (a > b || cycle > 0 && b == 0.0 && high == clip.end) continue
            fun local(point: Double) = (if (ping && cycle % 2 != 0) period - point else point).toFloat()
            val include = if (cycle == cycles.first) landed || reverse && last > period && !loop && !ping else loop
            emit(if (reverse) AudioSpan(local(b), local(a), include) else AudioSpan(local(a), local(b), include))
        }
    }
}
