package ru.hollowhorizon.hollowengine.client.models.internal.animations

import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.animation.NodeAnimationTrack
import ru.hollowhorizon.hollowengine.common.animation.NodeTrackProperty
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import kotlin.math.max

/**
 * Selectively imports or replaces [NodeAnimationTrack]s from another [AnimationAsset] or a
 * model's embedded [AnimationClip] into a target [AnimationAsset].
 */
object AnimationTrackImporter {
    enum class ConflictMode {
        /** Keeps existing tracks on the target and appends only missing `(node, property)` tracks. */
        ADD_MISSING,

        /** Replaces existing `(node, property)` tracks that match the imported set. */
        REPLACE_EXISTING,
    }

    /**
     * Merges node tracks from [source] matching [properties] (and optional [nodes] filter) into
     * [target], preserving unrelated node tracks, component property tracks, scene ops, events,
     * and sections on [target].
     */
    fun importTracks(
        target: AnimationAsset,
        source: AnimationAsset,
        properties: Set<NodeTrackProperty>,
        nodes: Set<String>? = null,
        mode: ConflictMode = ConflictMode.ADD_MISSING,
        extendDuration: Boolean = true,
    ): AnimationAsset {
        if (properties.isEmpty()) return target
        val normalizedFilter = nodes?.asSequence()?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()
        val imported = source.nodes.filter { track ->
            track.property in properties && (
                normalizedFilter == null ||
                    track.node in normalizedFilter ||
                    track.target?.importedPath?.lastOrNull()?.name in normalizedFilter
                )
        }
        if (imported.isEmpty()) return target

        val nextNodes = when (mode) {
            ConflictMode.ADD_MISSING -> {
                val existingKeys = target.nodes.mapTo(HashSet(), ::trackKey)
                val additions = imported.filter { trackKey(it) !in existingKeys }
                if (additions.isEmpty()) return target
                target.nodes + additions
            }

            ConflictMode.REPLACE_EXISTING -> {
                val replacingKeys = imported.mapTo(HashSet(), ::trackKey)
                target.nodes.filterNot { trackKey(it) in replacingKeys } + imported
            }
        }

        return target.copy(
            duration = if (extendDuration) max(target.duration, source.duration) else target.duration,
            nodes = nextNodes,
        )
    }

    /** Converts [clip] into node tracks via [AnimationClipConverter] and imports them into [target]. */
    fun importFromClip(
        target: AnimationAsset,
        clip: AnimationClip,
        model: Model? = null,
        properties: Set<NodeTrackProperty> = AnimationClipConverter.DEFAULT_PROPERTIES,
        nodes: Set<String>? = null,
        mode: ConflictMode = ConflictMode.ADD_MISSING,
        extendDuration: Boolean = true,
    ): AnimationAsset {
        if (properties.isEmpty()) return target
        val converted = AnimationClipConverter.toAnimationAsset(
            clip = clip,
            model = model,
            properties = properties,
        )
        return importTracks(
            target = target,
            source = converted,
            properties = properties,
            nodes = nodes,
            mode = mode,
            extendDuration = extendDuration,
        )
    }

    private fun trackKey(track: NodeAnimationTrack): Pair<String, NodeTrackProperty> {
        val identity = track.target?.let { addr ->
            val pathPart = addr.importedPath.joinToString("/") { "${it.name}#${it.occurrence}" }
            if (addr.instanceId == SceneAddress.SELF) pathPart else "${addr.instanceId}/$pathPart"
        }?.takeIf { it.isNotEmpty() } ?: track.node
        return identity to track.property
    }
}
