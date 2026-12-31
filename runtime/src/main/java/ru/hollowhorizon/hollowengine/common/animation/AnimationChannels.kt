package ru.hollowhorizon.hollowengine.common.animation

import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.models.LayerBlendMode
import java.util.Collections
import java.util.IdentityHashMap

internal val AnimationClipPlacement.overridesChannels: Boolean
    get() = channelOverride && target == null && blendMode == LayerBlendMode.Override &&
        mask.includes.isEmpty() && mask.excludes.isEmpty()

/** Evaluate inserted channels at their own clock before composing the owner's transforms. */
internal fun AnimationAsset.channelView(
    time: Float, client: Boolean, target: PoseTarget? = null, depth: Int = 0,
    evaluation: AnimatorEvaluationContext? = null, elapsed: Float = time, weight: Float = 1f,
): AnimationAsset {
    if (clips.none { it.overridesChannels }) return evaluateChannels(time, elapsed, weight, evaluation)
    val stack = Collections.newSetFromMap(IdentityHashMap<AnimationAsset, Boolean>())
    return channelView(time, client, target, depth, stack, evaluation, elapsed, weight)
}

private class Contribution(val asset: AnimationAsset, val time: Float, val weight: Float, val start: Float, val order: Int)

private fun AnimationAsset.channelView(
    time: Float, client: Boolean, target: PoseTarget?, depth: Int, stack: MutableSet<AnimationAsset>,
    evaluation: AnimatorEvaluationContext?, elapsed: Float, contribution: Float,
): AnimationAsset {
    var result = evaluateChannels(time, elapsed, contribution, evaluation)
    if (depth >= AnimationNla.MAX_NESTING_DEPTH || clips.none { it.overridesChannels }) return result
    stack.add(this)
    for (row in clips.groupBy { it.row }.toSortedMap().values) {
        if (row.none { it.overridesChannels }) continue
        val samples = AnimationNla.evaluateRow(row, time).mapNotNull { (placement, weight) ->
            if (!placement.overridesChannels) return@mapNotNull null
            val asset = placement.resolveClip(target, client)?.asset ?: return@mapNotNull null
            if (asset in stack) return@mapNotNull null
            val local = placement.localTimeAt(time, asset.duration) ?: return@mapNotNull null
            val frame = asset.channelView(local, client, target, depth + 1, stack, evaluation,
                placement.elapsedAt(time), contribution * weight)
            val masked = frame.copy(nodes = frame.nodes.mapNotNull { it.maskedBy(placement.mask) })
            Contribution(masked, local, weight, placement.start,
                row.indexOfFirst { it === placement })
        }
        if (samples.isNotEmpty()) result = result.mixRow(samples, time)
    }
    stack.remove(this)
    return result
}

private fun AnimationAsset.mixRow(samples: List<Contribution>, time: Float): AnimationAsset {
    val nodes = nodes.toMutableList()
    val fields = properties.toMutableList()
    fun NodeAnimationTrack.key() = (target ?: sceneTargetOf(listOf(node))) to property
    fun PropertyAnimationTrack.key() = Triple(target, componentId, property)
    for ((key, group) in samples.flatMap { sample -> sample.asset.nodes.map { sample to it } }.groupBy { it.second.key() }) {
        val index = nodes.indexOfFirst { it.key() == key }
        val original = nodes.getOrNull(index)
        val track = original ?: group.first().second
        val inputs = group.filter { (_, child) ->
            child.absoluteOrigin == track.absoluteOrigin && child.rotationChannels == track.rotationChannels
        }.map { it.first to it.second.curves }
        val curves = mixChannels(original?.curves.orEmpty(), inputs, time, track.property == NodeTrackProperty.ENABLED) { channel ->
            when {
                track.absoluteOrigin -> null
                track.rotationChannels == RotationChannels.VIEW_QUATERNION && channel == 3 -> 1f
                else -> track.property.rest
            }
        }
        if (curves.isEmpty()) continue
        val merged = track.copy(curves = curves)
        if (index < 0) nodes += merged else nodes[index] = merged
    }
    for ((key, group) in samples.flatMap { sample -> sample.asset.properties.map { sample to it } }.groupBy { it.second.key() }) {
        val index = fields.indexOfFirst { it.key() == key }
        val original = fields.getOrNull(index)
        val track = original ?: group.first().second
        val compatible = group.filter { track.valueType.isBlank() || it.second.valueType == track.valueType }
        val merged = if (track.discrete.isNotEmpty()) {
            val winner = compatible.mapNotNull { (sample, child) -> child.discreteAt(sample.time)?.let { sample to it } }
                .maxWithOrNull(compareBy({ it.first.weight }, { it.first.start }, { it.first.order })) ?: continue
            track.copy(discrete = listOf(DiscreteKey(0f, winner.second)), discreteVisible = true)
        } else {
            val type = AnimationValueTypes.byId(track.valueType) as? NumericType<*>
            val toggle = track.property == ComponentFields.ENABLED_PROPERTY || type?.kind == ComponentFields.Kind.TOGGLE
            val curves = mixChannels(original?.curves.orEmpty(), compatible.map { it.first to it.second.curves }, time, toggle, type)
            if (curves.isEmpty()) continue
            track.copy(curves = curves)
        }
        if (index < 0) fields += merged else fields[index] = merged
    }
    return copy(nodes = nodes, properties = fields)
}

private fun mixChannels(
    base: List<TrackCurve>, inputs: List<Pair<Contribution, List<TrackCurve>>>, time: Float,
    stepped: Boolean, type: NumericType<*>? = null, rest: (Int) -> Float? = { null },
): List<TrackCurve> {
    val result = base.associateByTo(linkedMapOf()) { it.channel }
    val active = inputs.flatMap { (sample, curves) ->
        curves.filter { it.visible && it.keys.isNotEmpty() }.map { sample to it }
    }
    for ((channel, group) in active.groupBy { it.second.channel }) {
        var sum = 0f
        var total = 0f
        for ((sample, curve) in group) {
            val weight = sample.weight * curve.influence
            sum += weight * AnimCurve(curve.keys).valueAt(sample.time, 0f, stepped)
            total += weight
        }
        if (total <= 0f) continue
        val source = result[channel]?.takeIf { it.visible && it.keys.isNotEmpty() }
        val amount = total.coerceAtMost(1f)
        val underlying = source?.let { AnimCurve(it.keys).valueAt(time, 0f, stepped) } ?: rest(channel)
        val remaining = if (underlying == null) 0f else (1f - amount) * (source?.influence ?: 1f)
        val influence = amount + remaining
        val value = when {
            remaining == 0f -> sum / total
            type != null && underlying != null -> type.blend(underlying, sum / total, amount / influence)
            else -> (sum / total * amount + (underlying ?: 0f) * remaining) / influence
        }
        result[channel] = TrackCurve(channel, keys = listOf(CurveKey(value = value)), influence = influence)
    }
    return result.values.toList()
}
