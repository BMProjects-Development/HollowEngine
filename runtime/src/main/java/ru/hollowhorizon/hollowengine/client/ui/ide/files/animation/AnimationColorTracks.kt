package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import ru.hollowhorizon.hollowengine.common.animation.PropertyAnimationTrack
import ru.hollowhorizon.hollowengine.common.models.ComponentFields

/** Separate scalar tracks can carry different visibility, locks and key selections. */
internal class AnimationColorTracks {
    private val channels = mutableMapOf<Pair<AnimationComponentKey, String>, List<String>>()

    fun clear() = channels.clear()

    fun bind(
        key: AnimationComponentKey, spec: Any, stored: Map<String, PropertyAnimationTrack>,
    ): List<ComponentFields.Field> = buildList {
        for (field in ComponentFields.animatable(spec)) {
            val scalar = if (stored.isEmpty()) emptyList() else ComponentFields.legacyChannels(field)
            if (scalar.none { it.name in stored }) {
                add(field)
                continue
            }
            val combined = stored[field.name]
            if (combined != null) add(field)
            val paths = scalar.mapIndexed { index, channel ->
                val track = stored[channel.name]
                if (combined == null || track != null) add(channel)
                when {
                    combined == null -> channel.name
                    track == null -> field.name
                    combined.curves.none { it.channel == index && it.visible && it.keys.isNotEmpty() } -> channel.name
                    track.curves.none { it.visible && it.keys.isNotEmpty() } -> field.name
                    stored.keys.indexOf(channel.name) > stored.keys.indexOf(field.name) -> channel.name
                    else -> field.name
                }
            }
            channels[key to field.name] = paths
        }
    }

    fun paths(key: AnimationComponentKey, field: String): List<String> =
        channels[key to field]?.distinct() ?: listOf(field)

    fun combinedChannels(key: AnimationComponentKey, field: String): List<Int>? {
        val paths = channels[key to field] ?: return null
        return paths.indices.filter { paths[it] == field }
    }

    fun project(key: AnimationComponentKey, field: ComponentFields.Field): List<ComponentFields.Field> {
        val paths = channels[key to field.name] ?: return listOf(field)
        val result = ComponentFields.legacyChannels(field).filterTo(mutableListOf()) { it.name in paths }
        if (field.name in paths) result += field
        return result
    }

    fun active(
        key: AnimationComponentKey, field: String, keyed: (String, Int) -> Boolean,
    ): Set<Int>? {
        val paths = channels[key to field] ?: return null
        return paths.indices.filterTo(mutableSetOf()) { keyed(paths[it], if (paths[it] == field) it else 0) }
    }

    fun hold(
        key: AnimationComponentKey, field: String, changes: Map<Int, Float>,
        write: (String, Map<Int, Float>) -> Unit,
    ) {
        val paths = channels[key to field] ?: return write(field, changes)
        val combined = mutableMapOf<Int, Float>()
        for ((index, value) in changes) {
            val path = paths.getOrNull(index) ?: continue
            if (path == field) combined[index] = value else write(path, mapOf(0 to value))
        }
        if (combined.isNotEmpty()) write(field, combined)
    }

    fun record(
        key: AnimationComponentKey, field: String, next: FloatArray, previous: FloatArray,
        write: (String, FloatArray, FloatArray) -> Unit,
    ) {
        val paths = channels[key to field] ?: return write(field, next, previous)
        val combined = previous.copyOf()
        for ((index, path) in paths.withIndex()) {
            if (path == field) combined[index] = next[index]
            else write(path, floatArrayOf(next[index]), floatArrayOf(previous[index]))
        }
        if (field in paths) write(field, combined, previous)
    }
}
