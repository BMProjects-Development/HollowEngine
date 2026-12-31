package ru.hollowhorizon.hollowengine.common.animation

import ru.hollowhorizon.hollowengine.common.models.AnimationPlayMode
import ru.hollowhorizon.hollowengine.common.playback.TimelineEvent

/** Wrapping and reverse spans shared by event delivery and pose sampling. */
class ClipCursor(var time: Float = 0f, var entering: Boolean = true) {
    private var backwards = false

    fun seek(at: Float) {
        time = at
        entering = true
        backwards = false
    }

    fun advanceWithEvents(
        asset: AnimationAsset, by: Float, mode: AnimationPlayMode,
        reached: (TimelineEvent) -> Unit,
    ): Float = advance(asset, by, mode) { from, to, landed ->
        val events = if (to < from) asset.events.asReversed() else asset.events
        for (event in events) {
            val crossed = if (to < from) event.time < from && event.time >= to
                else (event.time > from || landed && event.time == from) && event.time <= to
            if (crossed) reached(event)
        }
    }

    fun advance(
        asset: AnimationAsset, by: Float, mode: AnimationPlayMode,
        span: (Float, Float, Boolean) -> Unit,
    ): Float {
        val duration = asset.duration
        if (duration <= 0f) return 0f
        var left = by.coerceAtLeast(0f)
        do {
            val previous = left
            if (backwards) {
                val end = (time - left).coerceAtLeast(0f)
                span(time, end, false)
                left -= time - end
                time = end
                if (time > 0f) break
                backwards = false
            } else {
                val end = time + left
                if (time <= duration) span(time, minOf(end, duration), entering)
                entering = false
                time = end
                if (time < duration || mode == AnimationPlayMode.Once) break
                left = time - duration
                time = duration
                when (mode) {
                    AnimationPlayMode.Loop -> seek(0f)
                    AnimationPlayMode.PingPong -> backwards = true
                    else -> break
                }
            }
            if (left >= previous) break
        } while (left > 0f)
        return time
    }
}
