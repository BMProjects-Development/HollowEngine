package ru.hollowhorizon.hollowengine.common.animation

import ru.hollowhorizon.hollowengine.common.models.AnimationPlayMode

/** Channel index to selected key indices in the same stable time order as the editor. */
internal typealias ClipKeys = Map<Int, Set<Int>>

/** Indices refer to the immutable source asset, never to the order of the visible timeline rows. */
internal data class ClipSelection(
    val start: Float,
    val end: Float,
    val nodes: Map<Int, ClipKeys>,
    val properties: Map<Int, ClipKeys>,
    val propertyTypes: Map<Int, String> = emptyMap(),
) {
    val length get() = end - start

    fun extract(source: AnimationAsset, reference: String): ExtractedAnimation {
        require(start >= 0f && end <= source.duration && length > AnimationClipPlacement.DURATION_EPSILON)
        require(reference.isNotBlank())
        val nestedNodes = mutableListOf<NodeAnimationTrack>()
        val nestedFields = mutableListOf<PropertyAnimationTrack>()
        val remainingNodes = source.nodes.mapIndexedNotNull { index, track ->
            val selected = nodes[index] ?: return@mapIndexedNotNull track
            val split = split(track.curves, selected)
            nestedNodes += track.copy(curves = split.inside)
            if (split.outside.isEmpty()) null else track.copy(curves = split.outside)
        }
        val remainingFields = source.properties.mapIndexedNotNull { index, track ->
            val selected = properties[index] ?: return@mapIndexedNotNull track
            if (track.discrete.isNotEmpty()) {
                require(selected.keys == setOf(0))
                val keys = track.discrete.associateBy { it.time }.values.sortedBy { it.time }
                val (inside, outside) = partition(keys, selected.getValue(0)) { key ->
                    key.copy(time = localTime(key.time))
                }
                nestedFields += track.copy(discrete = inside)
                return@mapIndexedNotNull if (outside.isEmpty()) null else track.copy(discrete = outside)
            }
            val typeId = propertyTypes[index] ?: track.valueType
            val split = split(track.curves, selected)
            nestedFields += track.copy(curves = split.inside, valueType = typeId)
            if (split.outside.isEmpty()) null else track.copy(curves = split.outside, valueType = typeId)
        }
        require(nestedNodes.size == nodes.size && nestedFields.size == properties.size)
        require(nestedNodes.isNotEmpty() || nestedFields.isNotEmpty())
        val clip = AnimationAsset(source.previewTarget, length, nodes = nestedNodes, properties = nestedFields)
        val row = generateSequence(0) { it + 1 }.first { candidate ->
            source.clips.none { it.row == candidate && it.start <= end && it.end >= start }
        }
        val placement = AnimationClipPlacement(
            clip = reference, start = start, length = length, playMode = AnimationPlayMode.ClampForever,
            row = row, channelOverride = true,
        )
        return ExtractedAnimation(
            source.copy(nodes = remainingNodes, properties = remainingFields, clips = source.clips + placement),
            clip, placement,
        )
    }

    private class Split(val inside: List<TrackCurve>, val outside: List<TrackCurve>)

    private fun localTime(time: Float): Float {
        require(time in start..end)
        return time - start
    }

    private fun <T> partition(keys: List<T>, selected: Set<Int>, move: (T) -> T): Pair<List<T>, List<T>> {
        require(selected.isNotEmpty() && selected.all { it in keys.indices })
        val inside = mutableListOf<T>()
        val outside = mutableListOf<T>()
        keys.forEachIndexed { index, key ->
            if (index in selected) inside += move(key) else outside += key
        }
        return inside to outside
    }

    private fun split(curves: List<TrackCurve>, channels: ClipKeys): Split {
        val inside = mutableListOf<TrackCurve>()
        val outside = mutableListOf<TrackCurve>()
        for (curve in curves) {
            val indices = channels[curve.channel]
            if (indices == null) {
                outside += curve
                continue
            }
            val (moved, kept) = partition(curve.keys.sortedBy { it.time }, indices) { key ->
                key.copy(time = localTime(key.time))
            }
            inside += curve.copy(keys = moved)
            if (kept.isNotEmpty()) outside += curve.copy(keys = kept)
        }
        require(inside.isNotEmpty() && inside.size == channels.size)
        return Split(inside, outside)
    }
}

internal data class ExtractedAnimation(
    val parent: AnimationAsset, val clip: AnimationAsset, val placement: AnimationClipPlacement,
)
