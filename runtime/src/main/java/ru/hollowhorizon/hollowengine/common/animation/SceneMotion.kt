package ru.hollowhorizon.hollowengine.common.animation

import org.joml.Quaterniond
import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget
import ru.hollowhorizon.hollowengine.common.models.AnimationPlayMode
import ru.hollowhorizon.hollowengine.common.models.BoneMask
import ru.hollowhorizon.hollowengine.common.models.LayerBlendMode
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldSpace
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import kotlin.math.floor
import kotlin.math.sqrt

internal val NodeAnimationTrack.drivesScene get() = target?.isScene == true && !target.isExternal &&
    curves.any { it.visible && it.keys.isNotEmpty() }

/** A bone-only inclusion mask does not move the whole actor. */
internal val BoneMask.includesScene get() = includes.isEmpty() && includeScene

internal fun QuatF.orientation() = Quaterniond(x.toDouble(), y.toDouble(), z.toDouble(), w.toDouble()).normalize()
internal fun Quaterniond.rotation() = QuatF(x.toFloat(), y.toFloat(), z.toFloat(), w.toFloat())

/** Rigid displacement in the owner's frame at the start of the traversed interval. */
internal class SceneMotion(
    val offset: Vector3d = Vector3d(),
    val turn: Quaterniond = Quaterniond(),
    val axes: Int = 0,
    val rotates: Boolean = false,
) {
    val empty get() = axes == 0 && !rotates

    fun then(next: SceneMotion): SceneMotion {
        if (empty) return next
        if (next.empty) return this
        return SceneMotion(turn.transform(Vector3d(next.offset)).add(offset),
            Quaterniond(turn).mul(next.turn).normalize(), axes or next.axes, rotates || next.rotates)
    }

    fun inverse(): SceneMotion {
        val inverse = Quaterniond(turn).conjugate()
        return SceneMotion(inverse.transform(Vector3d(offset).negate()), inverse, axes, rotates)
    }

    fun repeat(count: Long): SceneMotion {
        var result = NONE
        var power = this
        var n = count
        while (n > 0) {
            if (n and 1L != 0L) result = result.then(power)
            n = n ushr 1
            if (n > 0) power = power.then(power)
        }
        return result
    }

    fun blend(other: SceneMotion, weight: Float, additive: Boolean = false, crossfade: Boolean = false): SceneMotion {
        if (weight <= 0f || other.empty && (empty || !crossfade)) return this
        if (empty && weight >= 1f) return other
        val w = weight.coerceAtMost(1f).toDouble()
        val p = Vector3d(offset)
        for (i in 0..2) {
            if (!crossfade && other.axes and (1 shl i) == 0 && other.offset[i] == 0.0) continue
            val v = other.offset[i]
            p.setComponent(i, if (additive) p[i] + v * w else p[i] + (v - p[i]) * w)
        }
        val q = when {
            !other.rotates && !crossfade -> turn
            additive -> Quaterniond(turn).mul(Quaterniond().slerp(other.turn, w)).normalize()
            else -> Quaterniond(turn).slerp(other.turn, w).normalize()
        }
        return SceneMotion(p, q, axes or other.axes, rotates || other.rotates)
    }

    fun from(base: SceneWorldSpace): SceneWorldSpace {
        val q = base.rotation.orientation()
        val point = Vector3d(offset).mul(base.scale.x.toDouble(), base.scale.y.toDouble(), base.scale.z.toDouble())
        return SceneWorldSpace(q.transform(point).add(base.position), if (rotates) q.mul(turn).normalize().rotation() else base.rotation, base.scale)
    }

    companion object {
        val NONE = SceneMotion()
    }
}

/** Integrates only played time. Seeks and jumps supply no interval. */
internal class SceneTrajectory(private val target: PoseTarget? = null, private val client: Boolean = false) {
    private val stack = ArrayDeque<AnimationAsset>()

    fun sample(asset: AnimationAsset, time: Float): SceneMotion {
        val initial = keys(asset.channelView(0f, client, target), 0f)
        return initial.then(between(asset, 0f, time.coerceIn(0f, asset.duration)))
    }

    fun between(
        asset: AnimationAsset, from: Float, to: Float, mode: AnimationPlayMode = AnimationPlayMode.Once,
    ): SceneMotion {
        val duration = asset.duration
        if (stack.size >= AnimationNla.MAX_NESTING_DEPTH || !duration.isFinite() || duration <= 0f ||
            !from.isFinite() || !to.isFinite() || from == to || asset.clips.isEmpty() && asset.nodes.none { it.drivesScene })
            return SceneMotion.NONE
        if (stack.any { it === asset }) return SceneMotion.NONE
        stack.addLast(asset)
        return try {
            if (to < from) forward(asset, to, from, mode).inverse() else forward(asset, from, to, mode)
        } finally {
            stack.removeLast()
        }
    }

    private fun forward(asset: AnimationAsset, from: Float, to: Float, mode: AnimationPlayMode): SceneMotion {
        val duration = asset.duration
        fun span(a: Float, b: Float) = interval(asset, a, b)
        return when (mode) {
            AnimationPlayMode.Once, AnimationPlayMode.ClampForever ->
                span(from.coerceIn(0f, duration), to.coerceIn(0f, duration))
            AnimationPlayMode.PingPong -> {
                fun reflected(time: Float): Float {
                    val phase = time.mod(2f * duration)
                    return if (phase <= duration) phase else 2f * duration - phase
                }
                val a = reflected(from)
                val b = reflected(to)
                if (b < a) span(b, a).inverse() else span(a, b)
            }
            AnimationPlayMode.Loop -> {
                val cycles = floor(to.toDouble() / duration).toLong() - floor(from.toDouble() / duration).toLong()
                val a = from.mod(duration)
                val b = to.mod(duration)
                if (cycles == 0L) span(a, b) else {
                    val first = span(a, duration)
                    val middle = if (cycles > 1) span(0f, duration).repeat(cycles - 1) else SceneMotion.NONE
                    first.then(middle).then(span(0f, b))
                }
            }
        }
    }

    private fun keys(asset: AnimationAsset, time: Float): SceneMotion {
        var axes = 0
        var offset: Vector3d? = null
        var rotation: Quaterniond? = null
        for (track in asset.nodes) {
            if (!track.drivesScene) continue
            if (track.property == NodeTrackProperty.POSITION) {
                val value = track.valueAt(time)
                offset = Vector3d(value.x.toDouble(), value.y.toDouble(), value.z.toDouble())
                for (curve in track.curves) if (curve.visible && curve.keys.isNotEmpty() && curve.channel in 0..2)
                    axes = axes or (1 shl curve.channel)
            } else rotation = track.rotationAt(time).orientation()
        }
        if (offset == null && rotation == null) return SceneMotion.NONE
        return SceneMotion(offset ?: Vector3d(), rotation ?: Quaterniond(), axes, rotation != null)
    }

    private fun interval(asset: AnimationAsset, from: Float, to: Float): SceneMotion {
        if (from >= to) return SceneMotion.NONE
        fun direct(a: Float, b: Float) = keys(asset, a).inverse().then(keys(asset, b))
        if (asset.clips.isEmpty()) return direct(from, to)
        val active = asset.clips.filter { it.start < to && it.end > from && it.target?.isExternal != true }
        if (active.isEmpty()) return direct(from, to)
        val rows = active.groupBy { it.row }.toSortedMap().values
        val boundaries = sortedSetOf(from, to)
        for (clip in active) {
            for (time in listOf(clip.start, clip.end, clip.start + clip.fadeIn, clip.end - clip.fadeOut))
                if (time > from && time < to) boundaries.add(time)
            for (key in clip.weightCurve) if (clip.start + key.time in from..to) boundaries.add(clip.start + key.time)
        }
        var result = SceneMotion.NONE
        var start = from
        for (end in boundaries) {
            if (end <= start) continue
            var motion = SceneMotion.NONE
            val own = direct(start, end)
            val placements = rows.map { averageWeights(it, start, end) }
            for (channels in listOf(false, true)) {
                if (channels) motion = motion.blend(own, 1f)
                for (row in placements) {
                    var mixed = SceneMotion.NONE
                    var total = 0f
                    var additive = false
                    for ((placement, weight) in row) {
                        if (placement.overridesChannels != channels || !placement.mask.includesScene) continue
                        val nested = placement.resolveClip(target, client)?.asset ?: AnimationAssets.of(placement.clip, client) ?: continue
                        val trim = placement.trimIn.coerceAtLeast(0f)
                        fun local(t: Float) = trim + (t - placement.start).coerceAtLeast(0f) * placement.safeSpeed
                        val delta = between(nested, local(start), local(end), placement.playMode)
                        if (delta.empty) continue
                        total += weight
                        mixed = mixed.blend(delta, weight / total, crossfade = true)
                        additive = placement.blendMode == LayerBlendMode.Additive
                    }
                    motion = motion.blend(mixed, total, additive)
                }
            }
            result = result.then(motion)
            start = end
        }
        return result
    }

    /** Two-point Gaussian quadrature integrates cubic fade weights exactly between their boundaries. */
    private fun averageWeights(
        row: List<AnimationClipPlacement>, from: Float, to: Float,
    ): List<EvaluatedClipPlacement> {
        val mid = (from + to) * 0.5f
        val active = row.filter { it.start < to && it.end > from }
        val single = active.singleOrNull()
        if (single != null && single.weightCurve.isEmpty() && from >= single.start + single.fadeIn &&
            to <= single.end - single.fadeOut) return AnimationNla.evaluateRow(active, mid)

        val offset = (to - from) * 0.5f / sqrt(3f)
        val left = AnimationNla.evaluateRow(active, mid - offset)
        val right = AnimationNla.evaluateRow(active, mid + offset)
        return active.sortedWith(compareBy<AnimationClipPlacement> { it.start }.thenBy { it.end }).mapNotNull { clip ->
            val a = left.firstOrNull { it.placement === clip }?.weight ?: 0f
            val b = right.firstOrNull { it.placement === clip }?.weight ?: 0f
            if (a + b > 0f) EvaluatedClipPlacement(clip, (a + b) * 0.5f) else null
        }
    }
}
