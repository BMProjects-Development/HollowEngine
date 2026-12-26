package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.*
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.eulerDegreesXyz
import kotlin.math.abs

internal data class BonePoseOffset(
    val position: Vec3f = Vec3f.ZERO,
    val rotation: QuatF = QuatF.IDENTITY,
    val scale: Vec3f = Vec3f.ONES,
) {
    companion object {
        val IDENTITY = BonePoseOffset()
    }
}

/** Unrecorded edits at one playhead position. Moving the playhead discards their undo steps. */
internal class AnimationPreviewEdits(private val timeline: TimelineController, private val colors: AnimationColorTracks) {
    private data class Held(
        val bones: Map<SceneAddress, BonePoseOffset> = emptyMap(),
        val visibility: Map<SceneAddress, Boolean> = emptyMap(),
        val fields: Map<Pair<AnimationComponentKey, String>, PropertyAnimationTrack> = emptyMap(),
    )
    private var state by mutableStateOf(Held())
    private var heldAt by mutableStateOf(Float.NaN)
    private val holding get() = !timeline.isPlaying && abs(timeline.currentTime - heldAt) <= EPSILON
    private val edits = HeldEdits(timeline.history, read = { state }, write = { state = it }, isCurrent = { holding })

    fun clear() {
        edits.forget()
        state = Held()
        heldAt = Float.NaN
    }

    private fun edit(change: Held.() -> Held) {
        if (!holding) clear()
        heldAt = timeline.currentTime
        edits.record { state = state.change() }
    }

    fun holdBone(address: SceneAddress, pose: BonePoseOffset) = edit { copy(bones = bones + (address to pose)) }
    fun holdVisibility(address: SceneAddress, shown: Boolean) = edit { copy(visibility = visibility + (address to shown)) }
    fun holdEnabled(key: AnimationComponentKey, enabled: Boolean) =
        holdChannels(key, ComponentFields.ENABLED_PROPERTY, mapOf(0 to enabled.channel()))

    fun holdFields(key: AnimationComponentKey, before: Any, after: Any, names: Collection<String>) = edit {
        names.fold(this) { current, field ->
            val step = ComponentFields.readDiscrete(after, field)
            if (step != null) {
                val track = PropertyAnimationTrack(key.target, key.id, field, discrete = listOf(DiscreteKey(0f, step)))
                return@fold current.copy(fields = current.fields + ((key to field) to track))
            }
            val old = ComponentFields.read(before, field) ?: return@fold current
            val next = ComponentFields.read(after, field) ?: return@fold current
            val changes = next.indices.filter { next[it] != old.getOrNull(it) }.associateWith { next[it] }
            current.withChannels(key, field, changes)
        }
    }

    fun holdChannels(key: AnimationComponentKey, field: String, changes: Map<Int, Float>) =
        edit { withChannels(key, field, changes) }

    private fun Held.withChannels(key: AnimationComponentKey, field: String, changes: Map<Int, Float>): Held {
        if (changes.isEmpty()) return this
        var result = this
        colors.hold(key, field, changes) { path, values -> result = result.withTrack(key, path, values) }
        return result
    }

    private fun Held.withTrack(key: AnimationComponentKey, field: String, changes: Map<Int, Float>): Held {
        val target = key to field
        val previous = fields[target]?.curves.orEmpty().filterNot { it.channel in changes }
        val curves = previous + changes.map { (channel, value) ->
            TrackCurve(channel, true, listOf(CurveKey(0f, value, CurveInterpolation.CONSTANT)))
        }
        val track = PropertyAnimationTrack(key.target, key.id, field, curves)
        return copy(fields = fields + (target to track))
    }

    fun bone(address: SceneAddress) = if (holding) state.bones[address] else null
    fun visibility(address: SceneAddress) = if (holding) state.visibility[address] else null
    fun enabled(key: AnimationComponentKey): Boolean? {
        if (!holding) return null
        val track = state.fields[key to ComponentFields.ENABLED_PROPERTY] ?: return null
        return ComponentFields.evaluateEnabled(track, timeline.currentTime, false)
    }

    fun hasComponent(key: AnimationComponentKey) = holding && state.fields.keys.any { it.first == key }

    fun releaseBone(address: SceneAddress) { state = state.copy(bones = state.bones - address) }
    fun releaseVisibility(address: SceneAddress) { state = state.copy(visibility = state.visibility - address) }
    fun releaseEnabled(key: AnimationComponentKey) = releaseField(key, ComponentFields.ENABLED_PROPERTY)
    fun releaseComponent(key: AnimationComponentKey) {
        state = state.copy(fields = state.fields.filterKeys { it.first != key })
    }

    fun releaseField(key: AnimationComponentKey, field: String) {
        state = state.copy(fields = state.fields - (key to field))
    }

    /** Replace only edited channels so untouched expressions and curves still drive the preview. */
    fun properties(
        original: List<PropertyAnimationTrack>,
        component: AnimationComponentKey? = null,
    ): List<PropertyAnimationTrack> {
        if (!holding || state.fields.isEmpty()) return original
        val overrides = state.fields.toMutableMap()
        if (component != null) overrides.keys.removeAll { it.first != component }
        val patched = original.map { track ->
            val key = track.componentKey() ?: return@map track
            val held = overrides.remove(key to track.property) ?: return@map track
            if (held.discrete.isNotEmpty()) return@map held
            val remaining = track.curves.filterNot { curve -> held.curves.any { it.channel == curve.channel } }
            track.copy(curves = held.curves + remaining)
        }
        return patched + overrides.values
    }

    fun apply(asset: AnimationAsset): AnimationAsset {
        if (!holding) return asset
        val (heldBones, heldVisibility) = state
        var result = asset
        if (heldBones.isNotEmpty() || heldVisibility.isNotEmpty()) {
            val held = heldBones.flatMap { (address, pose) ->
                listOfNotNull(
                    fixedTrack(address, NodeTrackProperty.POSITION, pose.position),
                    fixedTrack(address, NodeTrackProperty.ROTATION, pose.rotation.eulerDegreesXyz()),
                    if (address.isScene) null else fixedTrack(address, NodeTrackProperty.SCALE, pose.scale),
                )
            } + heldVisibility.map { (address, shown) ->
                val flag = if (shown) 1f else 0f
                fixedTrack(address, NodeTrackProperty.ENABLED, Vec3f(flag, flag, flag))
            }
            val replaced = held.mapTo(HashSet()) { it.targetAddress() to it.property }
            result =
                result.copy(nodes = result.nodes.filterNot { (it.targetAddress() to it.property) in replaced } + held)
        }
        return if (state.fields.isEmpty()) result else result.copy(properties = properties(asset.properties))
    }

    private fun fixedTrack(address: SceneAddress, property: NodeTrackProperty, value: Vec3f) = NodeAnimationTrack(
        node = address.displayName(),
        property = property,
        curves = listOf(value.x, value.y, value.z).mapIndexed { channel, axis ->
            TrackCurve(channel, true, listOf(CurveKey(0f, axis)))
        },
        target = address.takeUnless { it.isSelfRoot },
    )
}
