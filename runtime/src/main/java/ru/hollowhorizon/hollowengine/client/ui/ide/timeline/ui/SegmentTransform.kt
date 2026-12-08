package ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.animation.AnimationClipPlacement
import java.util.*
import kotlin.math.abs
import kotlin.math.max

/** Modal transform modes in the Dope Sheet (T/G = Move, R = Slip, S = Stretch/Scale). */
internal enum class SegmentTransformMode {
    MOVE, SLIP, STRETCH_LOOP, STRETCH_SPEED,
}

/** How close, in pixels, an edge of a dragged or transformed segment comes to a magnet before sticking. */
internal const val SegmentMagnetPixels = 8f

private const val MinSegmentLength = 0.05f
private const val MinScaleReachPx = 4f

/**
 * Collects magnetic snap targets across every shown [ru.hollowhorizon.hollowengine.client.ui.ide.timeline.SegmentLane]
 * in [controller] (excluding [excluded]), plus the current playhead and `0s`.
 */
internal fun collectSegmentMagnets(
    controller: TimelineController,
    excluded: Set<TimelineSegment>,
): List<Float> {
    if (TimelineSnap.isFree) return emptyList()
    val targets = ArrayList<Float>(16)
    targets += 0f
    targets += controller.currentTime
    controller.allShownLanes().forEach { lane ->
        lane.segments.forEach { other ->
            if (other !in excluded) {
                targets += other.start
                if (!lane.markers) targets += other.end
            }
        }
    }
    return targets
}

internal fun nearestMagnet(time: Float, magnets: List<Float>, reach: Float, extra: List<Float> = emptyList()): Float? {
    var best: Float? = null
    var bestDist = reach
    for (m in magnets) {
        val d = abs(m - time)
        if (d <= bestDist) {
            bestDist = d
            best = m
        }
    }
    for (m in extra) {
        val d = abs(m - time)
        if (d <= bestDist) {
            bestDist = d
            best = m
        }
    }
    return best
}

internal class SegmentTransformHost {
    private data class SegmentSnapshot(
        val pick: TimelineController.SegmentPick,
        val start: Float,
        val length: Float,
        val trimIn: Float,
        val speed: Float,
        val fadeIn: Float,
        val fadeOut: Float,
        val row: Int,
    )

    private data class KeySnapshot(
        val keyframe: Keyframe,
        val curve: ChannelCurve,
        val time: Float,
    )

    private sealed interface Target {
        class Segments(val snapshots: List<SegmentSnapshot>) : Target
        class Keys(val snapshots: List<KeySnapshot>, val pivotTime: Float) : Target
    }

    private class Active(
        val controller: TimelineController,
        val mode: SegmentTransformMode,
        val target: Target,
        val startPointerX: Float,
        val pxPerSec: Float,
    ) {
        var pointerX: Float = startPointerX
        var lastFactor: Float = 1f
        var lastDeltaSeconds: Float = 0f
    }

    private var current by mutableStateOf<Active?>(null)

    var pointerX = Float.NaN
    var pointerY = Float.NaN
    var content = UiRect.Zero
    var viewport = UiRect.Zero

    private var shiftX = 0f
    val onWrap: (Float, Float) -> Unit = { dx, _ -> shiftX += dx }

    val isActive: Boolean get() = current != null
    val activeMode: SegmentTransformMode? get() = current?.mode
    val currentPointerContentX: Float get() = current?.pointerX ?: 0f

    val scalePivotX: Float?
        get() {
            val act = current ?: return null
            if (act.mode != SegmentTransformMode.STRETCH_LOOP && act.mode != SegmentTransformMode.STRETCH_SPEED) return null
            return when (val t = act.target) {
                is Target.Keys -> act.controller.timeX(t.pivotTime, act.pxPerSec)
                is Target.Segments -> t.snapshots.firstOrNull()?.let { act.controller.timeX(it.start, act.pxPerSec) }
            }
        }

    fun move(contentX: Float) {
        val act = current ?: return
        act.pointerX = contentX + shiftX
        apply(act)
    }

    fun trackPointer(contentX: Float): Boolean {
        val act = current ?: return false
        act.pointerX = contentX + shiftX
        apply(act)
        return true
    }

    fun key(controller: TimelineController, key: Int, modifiers: Int, pxPerSec: Float): Boolean {
        val act = current
        if (act != null) {
            when {
                key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER -> {
                    finish(confirm = true)
                    return true
                }

                key == GLFW.GLFW_KEY_ESCAPE -> {
                    finish(confirm = false)
                    return true
                }

                HollowKeys.TIMELINE_MOVE.matches(key, modifiers) || HollowKeys.GRAB.matches(key, modifiers) -> {
                    switchMode(act, SegmentTransformMode.MOVE)
                    return true
                }

                HollowKeys.TIMELINE_SLIP.matches(key, modifiers) || HollowKeys.ROTATE.matches(key, modifiers) -> {
                    if (act.target is Target.Segments) switchMode(act, SegmentTransformMode.SLIP)
                    return true
                }

                HollowKeys.TIMELINE_STRETCH.matches(key, modifiers) || HollowKeys.SCALE.matches(key, modifiers) -> {
                    val next = if (act.target is Target.Segments && act.mode == SegmentTransformMode.STRETCH_LOOP) {
                        SegmentTransformMode.STRETCH_SPEED
                    } else {
                        SegmentTransformMode.STRETCH_LOOP
                    }
                    switchMode(act, next)
                    return true
                }
            }
            return true
        }

        val hasSegments = controller.selectedSegments.isNotEmpty()
        val hasKeys = controller.selectedKeyframes.isNotEmpty()
        if (!hasSegments && !hasKeys) return false

        val requested = when {
            HollowKeys.TIMELINE_MOVE.matches(key, modifiers) || HollowKeys.GRAB.matches(
                key,
                modifiers
            ) -> SegmentTransformMode.MOVE

            HollowKeys.TIMELINE_SLIP.matches(key, modifiers) || HollowKeys.ROTATE.matches(key, modifiers) -> {
                if (hasSegments) SegmentTransformMode.SLIP else return false
            }

            HollowKeys.TIMELINE_STRETCH.matches(key, modifiers) || HollowKeys.SCALE.matches(
                key,
                modifiers
            ) -> SegmentTransformMode.STRETCH_LOOP

            else -> return false
        }
        if (viewport.width > 0f && viewport.height > 0f && !viewport.contains(pointerX, pointerY)) return false
        val startX =
            if (pointerX.isFinite()) pointerX - content.x else controller.timeX(controller.currentTime, pxPerSec)
        return begin(controller, requested, startX, pxPerSec)
    }

    fun begin(
        controller: TimelineController,
        mode: SegmentTransformMode,
        startPointerX: Float,
        pxPerSec: Float,
    ): Boolean {
        shiftX = 0f
        val safePx = pxPerSec.coerceAtLeast(1f)
        val picks = controller.selectedSegments.toList()
        if (picks.isNotEmpty()) {
            val snapshots = picks.map { pick ->
                val seg = pick.segment
                SegmentSnapshot(pick, seg.start, seg.length, seg.trimIn, seg.speed, seg.fadeIn, seg.fadeOut, seg.row)
            }
            current = Active(controller, mode, Target.Segments(snapshots), startPointerX, safePx)
            return true
        }

        val keySnapshots = controller.selectedKeyframes.mapNotNull { keyframe ->
            val prop = controller.propertyOf(keyframe) ?: return@mapNotNull null
            if (controller.isLocked(prop)) return@mapNotNull null
            val curve = prop.curveOf(keyframe) ?: return@mapNotNull null
            KeySnapshot(keyframe, curve, keyframe.time)
        }
        if (keySnapshots.isEmpty()) return false
        val effectiveMode = if (mode == SegmentTransformMode.SLIP) return false else mode
        val pivotTime = if (keySnapshots.size > 1) {
            keySnapshots.map { it.time }.average().toFloat()
        } else {
            controller.currentTime
        }
        controller.beginHistoryTransaction(
            if (effectiveMode == SegmentTransformMode.MOVE) TimelineEdits.MOVE_KEYS else TimelineEdits.SCALE_KEYS,
        )
        current = Active(controller, effectiveMode, Target.Keys(keySnapshots, pivotTime), startPointerX, safePx)
        return true
    }

    fun click(button: Int): Boolean {
        if (current == null) return false
        finish(confirm = button != GLFW.GLFW_MOUSE_BUTTON_RIGHT)
        return true
    }

    fun finish(confirm: Boolean) {
        val act = current ?: return
        current = null
        shiftX = 0f
        if (!confirm) {
            restore(act)
            if (act.target is Target.Keys) act.controller.commitHistoryTransaction()
            return
        }
        when (val t = act.target) {
            is Target.Segments -> act.controller.commitSegmentBatch(t.snapshots.map { it.pick })
            is Target.Keys -> act.controller.commitHistoryTransaction()
        }
    }

    fun readoutText(): String? {
        val act = current ?: return null
        return when (val t = act.target) {
            is Target.Segments -> {
                val primary = t.snapshots.lastOrNull() ?: return null
                val seg = primary.pick.segment
                when (act.mode) {
                    SegmentTransformMode.MOVE -> {
                        val delta = seg.start - primary.start
                        val sign = if (delta >= 0f) "+" else ""
                        "${TimelineLang.TRANSFORM_MOVE.lang}  $sign${formatCompact(delta)}s"
                    }

                    SegmentTransformMode.SLIP -> {
                        "${TimelineLang.TRANSFORM_SLIP.lang}  ${formatCompact(seg.trimIn)}s"
                    }

                    SegmentTransformMode.STRETCH_LOOP -> {
                        "${TimelineLang.TRANSFORM_STRETCH_LOOP.lang}  ${formatCompact(seg.length)}s"
                    }

                    SegmentTransformMode.STRETCH_SPEED -> {
                        "${TimelineLang.TRANSFORM_STRETCH_SPEED.lang}  ${formatCompact(seg.speed)}× (${formatCompact(seg.length)}s)"
                    }
                }
            }

            is Target.Keys -> when (act.mode) {
                SegmentTransformMode.MOVE -> {
                    val sign = if (act.lastDeltaSeconds >= 0f) "+" else ""
                    "${TimelineLang.TRANSFORM_MOVE.lang}  $sign${formatCompact(act.lastDeltaSeconds)}s"
                }

                else -> "${TimelineLang.TRANSFORM_STRETCH_LOOP.lang}  ${formatCompact(act.lastFactor)}×"
            }
        }
    }

    private fun switchMode(act: Active, next: SegmentTransformMode) {
        val isStretchToggle =
            (act.mode == SegmentTransformMode.STRETCH_LOOP && next == SegmentTransformMode.STRETCH_SPEED) || (act.mode == SegmentTransformMode.STRETCH_SPEED && next == SegmentTransformMode.STRETCH_LOOP)
        restore(act)
        val anchorX = if (isStretchToggle) act.startPointerX else act.pointerX
        val replacement = Active(act.controller, next, act.target, anchorX, act.pxPerSec).also {
            it.pointerX = act.pointerX
            apply(it)
        }
        current = replacement
    }

    private fun restore(act: Active) {
        when (val t = act.target) {
            is Target.Segments -> t.snapshots.forEach { snap ->
                val seg = snap.pick.segment
                seg.start = snap.start
                seg.length = snap.length
                seg.trimIn = snap.trimIn
                seg.speed = snap.speed
                seg.fadeIn = snap.fadeIn
                seg.fadeOut = snap.fadeOut
                seg.row = snap.row
            }

            is Target.Keys -> {
                t.snapshots.forEach { snap -> snap.keyframe.time = snap.time }
                t.snapshots.map { it.curve }.distinct().forEach { it.sort() }
                act.controller.notifyKeysChanged()
            }
        }
    }

    private fun apply(act: Active) {
        when (val t = act.target) {
            is Target.Segments -> applySegments(act, t.snapshots)
            is Target.Keys -> applyKeys(act, t)
        }
    }

    private fun applyKeys(act: Active, target: Target.Keys) {
        val rawDelta = (act.pointerX - act.startPointerX) / act.pxPerSec
        val targets = when (act.mode) {
            SegmentTransformMode.MOVE -> {
                val anchor = target.snapshots.first().time
                val delta = snapTimelineTime(anchor + rawDelta) - anchor
                act.lastDeltaSeconds = delta
                target.snapshots.map { snap -> snap to (snap.time + delta) }
            }

            else -> {
                val pivotX = act.controller.timeX(target.pivotTime, act.pxPerSec)
                val fromDist = abs(act.startPointerX - pivotX)
                val factor = if (fromDist < MinScaleReachPx) {
                    (1f + rawDelta).coerceAtLeast(0.01f)
                } else {
                    (abs(act.pointerX - pivotX) / fromDist).coerceAtLeast(0.01f)
                }
                act.lastFactor = factor
                target.snapshots.map { snap ->
                    val scaled = target.pivotTime + (snap.time - target.pivotTime) * factor
                    snap to snapTimelineTime(scaled)
                }
            }
        }
        if (!keysCollide(target.snapshots, targets)) {
            targets.forEach { (snap, time) -> snap.keyframe.time = time }
            target.snapshots.map { it.curve }.distinct().forEach { it.sort() }
            act.controller.notifyKeysChanged()
        }
    }

    private fun keysCollide(snapshots: List<KeySnapshot>, targets: List<Pair<KeySnapshot, Float>>): Boolean {
        val moved = targets.groupBy({ it.first.curve }, { it.second })
        return moved.any { (curve, times) ->
            val still = curve.keyframes.filter { key -> snapshots.none { it.keyframe === key } }.map { it.time }
            val all = (times + still).sorted()
            all.zipWithNext().any { (a, b) -> abs(b - a) <= ChannelCurve.KEY_TIME_EPSILON }
        }
    }

    private fun applySegments(act: Active, snapshots: List<SegmentSnapshot>) {
        val rawDelta = (act.pointerX - act.startPointerX) / act.pxPerSec
        act.lastDeltaSeconds = rawDelta
        val excluded = Collections.newSetFromMap(IdentityHashMap<TimelineSegment, Boolean>()).apply {
            snapshots.forEach { add(it.pick.segment) }
        }
        val magnets = collectSegmentMagnets(act.controller, excluded)
        val reach = SegmentMagnetPixels / act.pxPerSec

        when (act.mode) {
            SegmentTransformMode.MOVE -> {
                val minStart = snapshots.minOf { it.start }
                val delta = snapTimelineTime(minStart + rawDelta) - minStart
                var bestDist = reach
                var snappedDelta: Float? = null
                for (snap in snapshots) {
                    val s = snap.start + delta
                    nearestMagnet(s, magnets, bestDist)?.let { target ->
                        bestDist = abs(target - s)
                        snappedDelta = target - snap.start
                    }
                    if (!snap.pick.lane.markers) {
                        val e = s + snap.length
                        nearestMagnet(e, magnets, bestDist)?.let { target ->
                            bestDist = abs(target - e)
                            snappedDelta = target - (snap.start + snap.length)
                        }
                    }
                }
                val finalDelta = max(-minStart, snappedDelta ?: delta)
                snapshots.forEach { snap ->
                    snap.pick.segment.start = (snap.start + finalDelta).coerceAtLeast(0f)
                }
            }

            SegmentTransformMode.SLIP -> {
                snapshots.forEach { snap ->
                    if (snap.pick.lane.markers) return@forEach
                    val seg = snap.pick.segment
                    seg.trimIn = (snap.trimIn - rawDelta * snap.speed).coerceAtLeast(0f)
                }
            }

            SegmentTransformMode.STRETCH_LOOP -> {
                snapshots.forEach { snap ->
                    if (snap.pick.lane.markers) return@forEach
                    val seg = snap.pick.segment
                    val rawEnd = snap.start + snap.length + rawDelta
                    val cycleMagnets = if (TimelineSnap.isFree) emptyList() else {
                        TimelineSegment.cycleSnapEnds(
                            anchorStart = snap.start,
                            anchorTrimIn = snap.trimIn,
                            anchorSpeed = snap.speed,
                            sourceDuration = seg.sourceDuration,
                            maxReachTime = max(rawEnd, snap.start) + reach * 4f + (seg.sourceDuration ?: 0f),
                        )
                    }
                    val snappedEnd =
                        snapTimelineTime(rawEnd).let { nearestMagnet(it, magnets, reach, cycleMagnets) ?: it }
                    val nextLength = (snappedEnd - snap.start).coerceAtLeast(MinSegmentLength)
                    seg.length = nextLength
                    seg.speed = snap.speed
                    seg.fadeIn = snap.fadeIn.coerceAtMost(nextLength)
                    seg.fadeOut = snap.fadeOut.coerceAtMost((nextLength - seg.fadeIn).coerceAtLeast(0f))
                }
            }

            SegmentTransformMode.STRETCH_SPEED -> {
                snapshots.forEach { snap ->
                    if (snap.pick.lane.markers) return@forEach
                    val seg = snap.pick.segment
                    val rawEnd = snap.start + snap.length + rawDelta
                    val snappedEnd = snapTimelineTime(rawEnd).let { nearestMagnet(it, magnets, reach) ?: it }
                    val nextLength = (snappedEnd - snap.start).coerceAtLeast(MinSegmentLength)
                    seg.length = nextLength
                    seg.fadeIn = snap.fadeIn.coerceAtMost(nextLength)
                    seg.fadeOut = snap.fadeOut.coerceAtMost((nextLength - seg.fadeIn).coerceAtLeast(0f))
                    if (seg.supportsTimeStretch) {
                        val contentSpan = snap.length * snap.speed
                        seg.speed = (contentSpan / nextLength).coerceIn(
                            AnimationClipPlacement.MIN_SPEED,
                            AnimationClipPlacement.MAX_SPEED,
                        )
                    }
                }
            }
        }
    }

    private fun formatCompact(value: Float): String =
        String.format(Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.')
}
