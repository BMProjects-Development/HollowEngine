package ru.hollowhorizon.hollowengine.common.animation

import ru.hollowhorizon.hollowengine.common.models.AnimationPlayMode
import ru.hollowhorizon.hollowengine.common.playback.PlaybackStep
import ru.hollowhorizon.hollowengine.common.playback.TimelineEvent

/** Forward sections, wrapping and reverse spans shared by event delivery and pose sampling. */
class ClipCursor(var time: Float = 0f, var entering: Boolean = true) {
    private var backwards = false

    fun seek(at: Float) {
        time = at
        entering = true
        backwards = false
    }

    fun advanceWithEvents(
        asset: AnimationAsset, by: Float, mode: AnimationPlayMode, condition: (String) -> Boolean,
        reached: (TimelineEvent) -> Unit,
    ): PlaybackStep = advance(asset, by, mode, condition) { from, to, landed ->
        val events = if (to < from) asset.events.asReversed() else asset.events
        for (event in events) {
            val crossed = if (to < from) event.time < from && event.time >= to
                else (event.time > from || landed && event.time == from) && event.time <= to
            if (crossed) reached(event)
        }
    }

    fun advance(
        asset: AnimationAsset, by: Float, mode: AnimationPlayMode, condition: (String) -> Boolean,
        span: (Float, Float, Boolean) -> Unit,
    ): PlaybackStep {
        val duration = asset.duration
        if (duration <= 0f) return PlaybackStep(0f, false)
        var left = by.coerceAtLeast(0f)
        var decided = false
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
                val step = asset.advance(time, left, entering, condition) { from, to, landed ->
                    if (from <= duration) span(from, minOf(to, duration), landed)
                }
                entering = false
                if (step.decided) decided = true
                time = step.time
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
        return PlaybackStep(time, decided)
    }
}
