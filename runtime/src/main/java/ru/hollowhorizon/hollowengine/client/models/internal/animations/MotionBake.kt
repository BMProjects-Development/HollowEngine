package ru.hollowhorizon.hollowengine.client.models.internal.animations

import ru.hollowhorizon.hollowengine.client.utils.Axis
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.nextDown

internal data class MotionPose(
    val offset: Vec3f, val angles: Vec3f, val turn: Vec3f, val localPosition: Vec3f, val localRotation: Vec3f,
)

private const val POSITION_ERROR = 0.0001f
private const val ANGLE_ERROR = 0.02f
private const val ZERO = 1e-6f

internal fun Vec3f.project(axes: Set<Axis>) =
    Vec3f(if (Axis.X in axes) x else 0f, if (Axis.Y in axes) y else 0f, if (Axis.Z in axes) z else 0f)

private fun Vec3f.channel(axis: Axis) = when (axis) {
    Axis.X -> x
    Axis.Y -> y
    Axis.Z -> z
}

internal fun TrackCurve.varies(): Boolean {
    if (!active) return false
    for (i in 1 until keys.size) {
        val a = keys[i - 1]
        val b = keys[i]
        if (a.value != b.value || a.interpolation == CurveInterpolation.BEZIER && (a.outValue != 0f || b.inValue != 0f))
            return true
    }
    return false
}

/** A change of origin affects values only. A change of units also scales handle heights. */
internal fun NodeAnimationTrack.shifted(axes: Set<Axis>, scale: Float) = curves.mapNotNull { curve ->
    if (Axis.entries.getOrNull(curve.channel) !in axes || !curve.varies()) return@mapNotNull null
    val start = AnimCurve(curve.keys).valueAt(0f)
    val keys = curve.keys.map { key ->
        key.copy(value = (key.value - start) * scale, inValue = key.inValue * scale, outValue = key.outValue * scale)
    }
    curve.copy(keys = keys)
}

internal fun NodeAnimationTrack.withoutMotion(extracted: List<TrackCurve>) = curves.mapNotNull { curve ->
    if (extracted.none { it.channel == curve.channel }) return@mapNotNull curve
    val start = AnimCurve(curve.keys).valueAt(0f)
    if (!absoluteOrigin && start == 0f) null else curve.copy(keys = listOf(CurveKey(value = start)))
}

internal class MotionSamples(
    private val frames: Map<Float, MotionPose>,
    private val steps: Set<Float>,
    private val probes: Map<Float, MotionPose>,
) {
    fun curves(axes: Set<Axis>, select: (MotionPose) -> Vec3f) = axes.sortedBy { it.ordinal }.mapNotNull { axis ->
        curve(axis, select, null, 0f)
    }

    fun residual(track: NodeAnimationTrack?, rest: Vec3f, select: (MotionPose) -> Vec3f): List<TrackCurve> {
        val existing = track?.curves.orEmpty()
        val fallback = if (track?.absoluteOrigin == true) rest else Vec3f.ZERO
        if (track?.rotationChannels == RotationChannels.VIEW_QUATERNION && existing.any { !it.visible && it.keys.isNotEmpty() })
            throw MotionExtractionException(MotionProblem.CONFLICT)
        val result = Axis.entries.mapNotNull { axis ->
            val old = existing.singleOrNull { it.channel == axis.ordinal }
            val original = old?.takeIf { it.active && track?.rotationChannels == RotationChannels.XYZ }
            val sampled = curve(axis, select, original, fallback.channel(axis))
            if (old != null && !old.visible && old.keys.isNotEmpty()) {
                if (sampled != null) throw MotionExtractionException(MotionProblem.CONFLICT)
                return@mapNotNull old
            }
            sampled
        }
        return result + existing.filter { it.channel > 2 && track?.rotationChannels != RotationChannels.VIEW_QUATERNION }
    }

    private fun curve(axis: Axis, select: (MotionPose) -> Vec3f, old: TrackCurve?, fallback: Float): TrackCurve? {
        val values = frames.mapValues { select(it.value).channel(axis) }
        if (old != null) {
            val original = AnimCurve(old.keys)
            if (values.all { (time, value) -> abs(original.valueAt(time) - value) < ZERO } &&
                probes.all { (time, pose) -> abs(original.valueAt(time) - select(pose).channel(axis)) < ZERO }) return old
        }
        val start = values.values.first()
        if (values.values.all { abs(it - start) < ZERO }) {
            if (abs(start - fallback) < ZERO) return null
            return TrackCurve(axis.ordinal, keys = listOf(CurveKey(value = start)))
        }
        return TrackCurve(axis.ordinal, keys = values.map { (time, value) ->
            CurveKey(time, value, if (time in steps) CurveInterpolation.CONSTANT else CurveInterpolation.LINEAR)
        })
    }
}

/** Refine in time order so the Euler branch used by one span starts where the previous span ended. */
internal class MotionBake(
    private val tracks: List<NodeAnimationTrack>,
    private val pose: (Float, MotionPose?) -> MotionPose,
) {
    private val frames = linkedMapOf<Float, MotionPose>()
    private val steps = mutableSetOf<Float>()
    private val probes = mutableMapOf<Float, MotionPose>()

    fun sample(duration: Float): MotionSamples {
        val times = sortedSetOf(0f, duration)
        for (track in tracks) for (curve in track.curves) {
            if (!curve.active) continue
            var previous: CurveKey? = null
            for (key in curve.keys) {
                if (previous != null && track.property == NodeTrackProperty.ROTATION &&
                    track.rotationChannels != RotationChannels.VIEW_QUATERNION) {
                    seedTurns(previous, key, times, duration)
                }
                if (key.time > 0f && key.time <= duration) {
                    times.add(key.time)
                    if (previous?.interpolation == CurveInterpolation.CONSTANT && previous.value != key.value) {
                        val before = key.time.nextDown()
                        times.add(before)
                        steps.add(before)
                    }
                }
                previous = key
            }
        }
        frames[0f] = pose(0f, null)
        var last = 0f
        for (time in times) {
            if (time > last) refine(last, time, 0)
            last = time
        }
        return MotionSamples(frames, steps, probes)
    }

    /** A quaternion at either end alone cannot distinguish a held pose from several complete turns. */
    private fun seedTurns(a: CurveKey, b: CurveKey, times: MutableSet<Float>, duration: Float) {
        if (a.interpolation == CurveInterpolation.CONSTANT || a.time >= duration || b.time <= 0f) return
        val handles = if (a.interpolation == CurveInterpolation.BEZIER) abs(a.outValue) + abs(b.inValue) else 0f
        val parts = ceil((abs(b.value - a.value) + handles) / 90f).toInt()
        if (parts > MAX_FRAMES) throw MotionExtractionException(MotionProblem.PRECISION)
        for (index in 1 until parts) {
            val time = a.time + (b.time - a.time) * (index.toFloat() / parts)
            if (time > 0f && time < duration) times += time
            if (times.size > MAX_FRAMES) throw MotionExtractionException(MotionProblem.PRECISION)
        }
    }

    private fun refine(a: Float, b: Float, depth: Int) {
        if (frames.size >= MAX_FRAMES) throw MotionExtractionException(MotionProblem.PRECISION)
        val first = frames.getValue(a)
        val middle = a + (b - a) * 0.5f
        if (a in steps || middle == a || middle == b) {
            frames[b] = pose(b, first)
            return
        }
        val leftTime = a + (middle - a) * 0.5f
        val rightTime = middle + (b - middle) * 0.5f
        val left = pose(leftTime, first)
        val mid = pose(middle, left)
        val right = pose(rightTime, mid)
        val end = pose(b, right)
        fun fits(sample: MotionPose, weight: Float): Boolean {
            fun matches(get: (MotionPose) -> Vec3f, tolerance: Float): Boolean {
                val error = get(sample) - get(first).mix(get(end), weight)
                return (error dot error) <= tolerance * tolerance
            }
            return matches(MotionPose::offset, POSITION_ERROR) && matches(MotionPose::turn, ANGLE_ERROR) &&
                matches(MotionPose::localPosition, POSITION_ERROR) && matches(MotionPose::localRotation, ANGLE_ERROR)
        }
        if (fits(left, 0.25f) && fits(mid, 0.5f) && fits(right, 0.75f)) {
            probes[leftTime] = left
            probes[middle] = mid
            probes[rightTime] = right
            frames[b] = end
        } else {
            if (depth >= 20 || b - a <= 2e-5f) throw MotionExtractionException(MotionProblem.PRECISION)
            refine(a, middle, depth + 1)
            refine(middle, b, depth + 1)
        }
    }

    private companion object {
        const val MAX_FRAMES = 65536
    }
}
