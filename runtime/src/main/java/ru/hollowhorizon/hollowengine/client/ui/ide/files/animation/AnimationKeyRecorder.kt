package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.*
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import kotlin.math.abs
import ru.hollowhorizon.hollowengine.generated.Lang

internal fun Vec3f.channels() = floatArrayOf(x, y, z)
internal fun Boolean.channel() = if (this) 1f else 0f

/** Key edits go through the timeline's history and its single change notification. */
internal class AnimationKeyRecorder(
    private val listing: AnimationTrackListing,
    private val timeline: TimelineController,
    private val tracks: AnimationTimelineTracks,
    private val preview: AnimationPreviewEdits,
    private val attachments: AnimationAttachments,
) {
    fun record(id: String, values: FloatArray, previous: FloatArray): Boolean {
        val track = tracks.propertyOf(id) ?: return false
        if (!timeline.isRecording || timeline.isLocked(track)) return false
        val changes = values.indices.filter { abs(values[it] - previous.getOrElse(it) { 0f }) > KEY_EPSILON }
            .associateWith { values[it] }
        if (changes.isEmpty()) return false
        listing.pin(id)
        val channels = if ((track.type as? ViewRotationType)?.format == RotationChannels.VIEW_QUATERNION)
            values.indices.associateWith { values[it] } else changes
        timeline.recordKeys(track, channels, previous)
        return true
    }

    fun record(id: String, value: DiscreteValue): Boolean {
        val track = tracks.propertyOf(id) ?: return false
        if (!timeline.isRecording || timeline.isLocked(track)) return false
        if ((track.defaultValue as? DiscreteValue)?.accepts(value) != true) return false
        listing.pin(id)
        timeline.recordDiscrete(track, value)
        return true
    }

    fun toggle(id: String, values: FloatArray?, discrete: DiscreteValue? = null): Boolean {
        val property = tracks.propertyOf(id) ?: return false
        if (timeline.isLocked(property)) return false
        if (property.isKeyed()) {
            timeline.clearSelection()
            listing.unpin(property.id)
            timeline.edit(TimelineEdits.DELETE_KEYS) { property.curves.forEach { it.keyframes.clear() } }
        } else {
            listing.pin(id)
            timeline.edit(TimelineEdits.ADD_KEY) {
                timeline.select(insertKeys(property, values, discrete), additive = false)
            }
        }
        return true
    }

    private fun insertKeys(property: AnimProperty<*>, values: FloatArray?, step: DiscreteValue?): List<Keyframe> {
        val channels = tracks.fieldTargets[property.id]?.let { (key, field) -> tracks.colors.combinedChannels(key, field) }
        val time = timeline.currentTime
        if (channels == null || values == null) return timeline.insertKeys(property, time, values, step)
        return channels.map { timeline.setKey(property.curves[it], time, values[it], selectKey = false) }
    }

    fun keyPicked(keys: List<Pair<AnimProperty<*>, FloatArray?>>, steps: Map<String, DiscreteValue>) {
        val editable = keys.filterNot { timeline.isLocked(it.first) }
        if (editable.isEmpty()) return
        timeline.edit(TimelineEdits.ADD_KEY) {
            val added = editable.flatMap { (property, values) ->
                listing.pin(property.id)
                tracks.fieldTargets[property.id]?.let { (key, field) -> preview.releaseField(key, field) }
                insertKeys(property, values, steps[property.id])
            }
            timeline.select(added, additive = false)
        }
    }

    fun attach(
        key: AnimationComponentKey, entry: AnimationComponentEntry, target: SceneAddress,
        before: Any, after: ChildOf, wasEnabled: Boolean,
    ): Boolean {
        val base = entry.spec
        val oldWeight = ComponentFields.read(before, "weight")?.singleOrNull() ?: return false
        val oldPosition = ComponentFields.read(before, "positionOffset") ?: return false
        val oldRotation = ComponentFields.read(before, "rotationOffset") ?: return false
        val oldScale = ComponentFields.read(before, "scaleOffset") ?: return false
        val enabled = tracks.propertyOf(fieldId(key, ComponentFields.ENABLED_PROPERTY)) ?: return false
        val position = tracks.propertyOf(fieldId(key, "positionOffset")) ?: return false
        val rotation = tracks.propertyOf(fieldId(key, "rotationOffset")) ?: return false
        val scale = tracks.propertyOf(fieldId(key, "scaleOffset")) ?: return false
        val weight = tracks.propertyOf(fieldId(key, ChildOf::weight.name)) ?: return false
        if (listOf(enabled, position, rotation, scale, weight).any(timeline::isLocked)) return false
        val label = UndoLabel(Lang.Hollowengine.Gui.MontageEditor.CHILD_OF_ATTACH_KEEP_POSE)
        timeline.history.transaction {
            if (entry.targetAddress() != target) {
                val updated = when (base) {
                    is ChildOf -> ComponentConfig.snapshot(base)
                    is ComponentConfig -> base
                    else -> return false
                }.with("target", target)
                if (!attachments.write(key, updated, entry.enabled, label = label)) return false
            }
            timeline.edit(label) {
                transition(enabled, floatArrayOf(1f), floatArrayOf(wasEnabled.channel()))
                if (oldWeight != after.weight)
                    transition(weight, floatArrayOf(after.weight), floatArrayOf(oldWeight))
                transition(position, after.positionOffset.channels(), oldPosition)
                transition(rotation, after.rotationOffset.channels(), oldRotation)
                transition(scale, after.scaleOffset.channels(), oldScale)
            }
            preview.releaseComponent(key)
        }
        return true
    }

    fun detach(
        key: AnimationComponentKey, address: SceneAddress, wasEnabled: Boolean,
        offset: RestRelativePoseOffset, previous: (SceneAddress, NodeTrackProperty) -> Vec3f,
    ): Boolean {
        val enabled = tracks.propertyOf(fieldId(key, ComponentFields.ENABLED_PROPERTY)) ?: return false
        val position = tracks.propertyOf(boneId(address, NodeTrackProperty.POSITION)) ?: return false
        val rotation = tracks.propertyOf(boneId(address, NodeTrackProperty.ROTATION)) ?: return false
        val scale = if (address.isScene) null else tracks.propertyOf(boneId(address, NodeTrackProperty.SCALE)) ?: return false
        if (listOfNotNull(enabled, position, rotation, scale).any(timeline::isLocked)) return false
        timeline.edit(UndoLabel(Lang.Hollowengine.Gui.MontageEditor.CHILD_OF_DETACH_KEEP_POSE)) {
            transition(enabled, floatArrayOf(0f), floatArrayOf(wasEnabled.channel()))
            transition(position, offset.position.channels(), previous(address, NodeTrackProperty.POSITION).channels())
            transition(rotation, rotation.channelsFor(offset.rotationEulerDeg, timeline.currentTime),
                rotation.channelsFor(previous(address, NodeTrackProperty.ROTATION), timeline.currentTime))
            if (scale != null) transition(scale, offset.scale.channels(), previous(address, NodeTrackProperty.SCALE).channels())
        }
        preview.releaseEnabled(key)
        preview.releaseBone(address)
        return true
    }

    private fun transition(property: AnimProperty<*>, values: FloatArray, previous: FloatArray) {
        listing.pin(property.id)
        val time = timeline.currentTime
        property.curves.forEachIndexed { channel, curve ->
            val value = values.getOrNull(channel) ?: return@forEachIndexed
            val before = previous.getOrNull(channel) ?: value
            if (curve.keyframes.isEmpty() && time > KEY_EPSILON) {
                timeline.setKey(curve, 0f, before, selectKey = false).interpolation = CurveInterpolation.CONSTANT
            } else {
                curve.keyframes.filter { it.time < time - KEY_EPSILON }.maxByOrNull { it.time }?.let { prev ->
                    prev.interpolation = CurveInterpolation.CONSTANT
                }
            }
            timeline.setKey(curve, time, value, selectKey = false).interpolation = CurveInterpolation.CONSTANT
        }
    }
}
