package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.scene.SceneAnimationPlayback
import ru.hollowhorizon.hollowengine.client.ui.ide.files.EditableAnimation
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.ParticipantPreview
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.initial
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxDrivenValue
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.*
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.PlaybackLanes
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.PlaybackPick
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.eulerDegreesXyz
import ru.hollowhorizon.hollowengine.common.utils.math.eulerRotationXyz
import java.util.*
import kotlin.math.abs
import ru.hollowhorizon.hollowengine.generated.Lang

/** What the author picked on the animation's timeline. */
internal sealed interface AnimationPick {
    data class Playback(val pick: PlaybackPick) : AnimationPick
    data class Component(val key: AnimationComponentKey) : AnimationPick
    data class Clip(val id: String) : AnimationPick
    data class Audio(val id: String) : AnimationPick
}

private val animationClipboard = TimelineClipboard()

internal class AnimationTimelineSession(
    internal val document: EditableAnimation,
    selfIdProvider: () -> String? = { null },
    private val previewView: (() -> Matrix4f)? = null,
    sceneRoot: () -> SceneObject?,
) {
    val timeline = TimelineController(document.history)

    /** Told when the author picks a block or a marker, or lets go of it. */
    var onPick: ((AnimationPick?) -> Unit)? = null

    /** NLA clip lanes, clipboard, CRUD, and weight curves. */
    val clips: AnimationClipLanes = AnimationClipLanes(
        document = document,
        timeline = timeline,
        sceneRoot = sceneRoot,
        selfIdProvider = selfIdProvider,
        onTouchTarget = { path -> listing.touchBone(addressFor(path)) },
        onSyncRequested = { sync(builtScene) },
        onPickClip = { id -> onPick?.invoke(id?.let(AnimationPick::Clip)) },
    )

    val playback = PlaybackLanes(
        read = { animation.events },
        edit = { label, mergeKey, change ->
            document.edit(mergeKey = mergeKey, label = UndoLabel(label)) { it.copy(events = change(it.events)) }
        },
    )

    private val colors = AnimationColorTracks()
    private val preview = AnimationPreviewEdits(timeline, colors)
    val attachments = AnimationAttachments(document, { onPick?.invoke(it) }, preview::releaseComponent)
    val audio = AnimationAudioLanes(this)
    internal val actorLabels get() = attachments.actorLabels
    internal val actorRoots get() = attachments.actors
    internal val tracks = AnimationTimelineTracks(timeline, document, clips, attachments, audio, colors)
    val listing: AnimationTrackListing = AnimationTrackListing(timeline, clips, tracks, audio)
    private val recorder = AnimationKeyRecorder(listing, timeline, tracks, preview, attachments)
    private var builtFor = -1
    private var builtScene: Any? = null
    private var loaded: AnimationAsset? = null
    private val animation: AnimationAsset get() = document.animation

    private var lastSeek = 0
    private var lastLoop = 0
    val time: Float get() = timeline.currentTime
    val elapsed: Float get() = timeline.elapsedTime

    val isRecording: Boolean get() = timeline.isRecording

    internal val extraction = ClipExtraction(this, tracks::selectedChannels)

    init {
        timeline.onlyKeyed = true
        timeline.keyClipboard = animationClipboard
        timeline.canEditKeys = { !document.readOnly }
        timeline.resolvePasteTracks = listing::resolvePasteTracks
        timeline.keyMenuItems = extraction::menu
        timeline.onChanged = {
            commit()
            listing.applyListing()
        }

        timeline.onTimeChanged = preview::clear
        playback.onPick = { pick -> onPick?.invoke(pick?.let(AnimationPick::Playback)) }
        timeline.segmentActions = AnimationSegmentActions(this)
        timeline.lanes += clips.rootLane
        timeline.lanes += playback.lanes
        audio.install()
    }

    fun setParticipants(actors: Map<UUID, ParticipantPreview>) {
        attachments.actors = actors.mapValues { it.value.rest }
        attachments.actorLabels = actors.mapValues { it.value.label }
        tracks.restValue = { address, property ->
            if (address.isScene) actors[address.owner]?.source?.initial(property) else null
        }
        listing.reload(componentEntries())
        refreshSegments()
    }

    fun sync(sceneKey: Any? = builtScene) {
        if (builtFor == document.revision && builtScene == sceneKey) return
        val asset = animation
        val previous = loaded
        val rebuild = previous == null || builtScene != sceneKey || previous.nodes != asset.nodes ||
            previous.properties != asset.properties || previous.previewTarget != asset.previewTarget ||
            previous.attachments.size != asset.attachments.size || previous.attachments.indices.any { i ->
                val before = previous.attachments[i]
                val after = asset.attachments[i]
                before.id != after.id || before.target != after.target || before.component != after.component
            } ||
            previous.audio != asset.audio ||
            previous.clips.map { it.target }.distinct() != asset.clips.map { it.target }.distinct() ||
            previous.clips.filter { it.weightCurve.isNotEmpty() } != asset.clips.filter { it.weightCurve.isNotEmpty() }
        timeline.workAreaEnd = asset.duration.takeIf { it > AnimationClipPlacement.DURATION_EPSILON } ?: MIN_DURATION
        if (rebuild) listing.reload(componentEntries())
        refreshSegments()
        builtFor = document.revision
        builtScene = sceneKey
        loaded = asset
    }

    private fun commit() {
        if (document.readOnly) return
        val duration = animation.duration
        val inSync = document.revision == builtFor
        tracks.commit()
        if (inSync) {
            if (duration != animation.duration) refreshSegments()
            loaded = animation
            builtFor = document.revision
        }
    }

    internal fun refreshSegments() {
        val picks = timeline.selectedSegments.map { it.lane.id to it.segment.id }
        playback.refresh()
        clips.refreshSegments()
        audio.refresh()
        attachments.refresh(tracks::specOf)
        if (picks.isEmpty()) return
        val lanes = (clips.allLanes + playback.lanes + attachments.lanes + audio.lanes).associateBy { it.id }
        val again = picks.mapNotNull { (laneId, id) ->
            val lane = lanes[laneId] ?: return@mapNotNull null
            val segment = lane.segments.firstOrNull { it.id == id } ?: return@mapNotNull null
            TimelineController.SegmentPick(lane, segment)
        }
        timeline.selectSegments(again, additive = false, notify = again.size != picks.size)
    }

    internal fun currentSceneRoot() = clips.currentSceneRoot()

    fun componentEntries(path: List<String>? = null) = attachments.entries(currentSceneRoot(), path)

    fun componentEntry(key: AnimationComponentKey, rootOverride: SceneObject? = currentSceneRoot()) =
        attachments.entry(key, rootOverride?.takeUnless { it.isRemoved || it.scene.isClosed })

    fun addressFor(path: List<String>, fallbackName: String = "") = tracks.addressFor(path, fallbackName)

    fun addressFor(node: SceneObject, rootOverride: SceneObject? = currentSceneRoot()) = tracks.addressFor(node, rootOverride)

    internal fun setExpression(id: String, channel: Int, expression: String) {
        val track = tracks.propertyOf(id) ?: return
        if (document.readOnly || timeline.isLocked(track) || track.type is DiscretePropertyType) return
        val curve = track.curves.getOrNull(channel) ?: return
        if (expression == curve.expression) return
        preview.clear()
        timeline.edit(TimelineEdits.EDIT_VALUE) { curve.expression = expression }
    }

    private fun sampled() = animation.channelView(time, client = true, elapsed = elapsed)

    private fun keyedSpec(key: AnimationComponentKey, base: Any): Any {
        timeline.observeKeys()
        return ComponentFields.driveAll(base, sampled().properties.filter { it.componentKey() == key }, time, 1f)
    }

    fun shownSpec(key: AnimationComponentKey, base: Any): Any {
        if (!preview.hasComponent(key)) return keyedSpec(key, base)
        timeline.observeKeys()
        val tracks = sampled().properties.filter { it.componentKey() == key }
        return ComponentFields.driveAll(base, preview.properties(tracks, key), time, 1f)
    }

    fun addComponent(path: List<String>, spec: Any, isScene: Boolean = false, owner: UUID? = null): AnimationComponentKey? {
        val key = AnimationComponentKey(path, UUID.randomUUID(), isScene, owner)
        val added = if (spec is ComponentType<*>) attachments.add(key, spec)
            else attachments.write(key, spec, true, label = UndoLabel(Lang.Hollowengine.Gui.RigEditor.ATTACH))
        if (!added) return null
        listing.touchComponent(key)
        return key
    }

    /** Whether [ComponentFields.ENABLED_PROPERTY] of component [key] currently has keyframes. */
    fun isComponentEnabledAnimated(key: AnimationComponentKey): Boolean =
        isAnimated(key, ComponentFields.ENABLED_PROPERTY)

    /** Keyed runtime enabled state of component [key] at the playhead, falling back to [baseEnabled]. */
    private fun keyedComponentEnabled(key: AnimationComponentKey, baseEnabled: Boolean): Boolean {
        timeline.observeKeys()
        val track = sampled().properties.firstOrNull {
            it.componentKey() == key && it.property == ComponentFields.ENABLED_PROPERTY
        } ?: return baseEnabled
        return ComponentFields.evaluateEnabled(track, timeline.currentTime, baseEnabled)
    }

    fun shownComponentEnabled(key: AnimationComponentKey, baseEnabled: Boolean) =
        preview.enabled(key) ?: keyedComponentEnabled(key, baseEnabled)

    /** Toggles keyframing of component [key]'s enabled state at the playhead. */
    fun toggleComponentEnabled(key: AnimationComponentKey) {
        val entry = componentEntry(key) ?: return
        listing.touchComponent(key)
        val shown = shownComponentEnabled(key, entry.enabled)
        if (recorder.toggle(fieldId(key, ComponentFields.ENABLED_PROPERTY), floatArrayOf(shown.channel()))) {
            preview.releaseEnabled(key)
        }
    }

    /** Edits component [key]'s enabled flag: keys while recording, holds if animated, otherwise edits authored state. */
    fun editComponentEnabled(key: AnimationComponentKey, entry: AnimationComponentEntry, enabled: Boolean) {
        val shown = shownComponentEnabled(key, entry.enabled)
        if (shown == enabled) return
        when {
            isRecording -> {
                listing.touchComponent(key)
                val before = keyedComponentEnabled(key, entry.enabled)
                val id = fieldId(key, ComponentFields.ENABLED_PROPERTY)
                if (recorder.record(id, floatArrayOf(enabled.channel()), floatArrayOf(before.channel()))) {
                    preview.releaseEnabled(key)
                }
            }
            isComponentEnabledAnimated(key) -> {
                listing.touchComponent(key)
                preview.holdEnabled(key, enabled)
            }
            else -> attachments.write(key, entry.spec, enabled, "comp-en-${key.storageKey()}")
        }
    }

    fun attachChildOfKeepingPose(
        node: SceneObject,
        key: AnimationComponentKey,
        entry: AnimationComponentEntry,
        targetAddress: SceneAddress,
    ): Boolean {
        sync()
        val computed = if (key.isScene) ChildOfKeepPose.computeAttachOffsets(node.scene, targetAddress)
            else ChildOfKeepPose.computeAttachOffsets(node, targetAddress)
        if (computed == null) return false
        if (entry.spec.componentClass != ChildOf::class.java) return false
        val keyedSpecNow = keyedSpec(key, entry.spec)
        val wasEnabled = keyedComponentEnabled(key, entry.enabled)
        listing.touchComponent(key)
        return recorder.attach(key, entry, targetAddress, keyedSpecNow, computed, wasEnabled)
    }

    fun detachChildOfKeepingPose(
        node: SceneObject,
        key: AnimationComponentKey,
        entry: AnimationComponentEntry,
    ): Boolean {
        sync()
        val address = if (key.isScene) SceneAddress.scene(key.owner) else addressFor(node)
        val restOffset = if (address.isScene) {
            val pose = (node.scene.transformParent as? SceneMotionPreview)?.matrix ?: return false
            RestRelativePoseOffset(pose.getTranslation(), pose.getRotation().eulerDegreesXyz(), Vec3f.ONES)
        } else {
            val desiredLocal = ChildOfKeepPose.computeDetachLocalTransform(node) ?: return false
            ChildOfKeepPose.computeRestRelativeOffset(node, desiredLocal)
        }
        listing.touchComponent(key)
        listing.touchBone(address)
        return recorder.detach(key, address, keyedComponentEnabled(key, entry.enabled), restOffset, ::keyedValue)
    }

    fun recordComponentFields(key: AnimationComponentKey, base: Any, after: Any, fields: Collection<String>) {
        if (!isRecording || fields.isEmpty()) return
        val keyed = keyedSpec(key, base)
        document.history.transaction {
            for (field in fields) {
                val step = ComponentFields.readDiscrete(after, field)
                if (step != null) {
                    if (recorder.record(fieldId(key, field), step)) preview.releaseField(key, field)
                    continue
                }
                val value = ComponentFields.read(after, field) ?: continue
                val was = ComponentFields.read(keyed, field) ?: continue
                keyField(key, field, value, was)
            }
        }
    }

    fun editComponentSpec(
        key: AnimationComponentKey,
        entry: AnimationComponentEntry,
        updatedSpec: Any,
        mergeKey: String? = null,
    ) {
        val after = if (updatedSpec is Component) ComponentConfig.snapshot(updatedSpec) else updatedSpec
        val base = if (entry.spec is Component) ComponentConfig.snapshot(entry.spec) else entry.spec
        val shown = shownSpec(key, base)
        val changed = ComponentFields.changed(shown, after)
        if (changed.isEmpty()) return

        val animatable = ComponentFields.keyableChanges(shown, after)
        val (timed, unkeyed) = changed.partition { it in animatable && (isRecording || isAnimated(key, it)) }
        if (isRecording) {
            recordComponentFields(key, base, after, timed)
        } else if (timed.isNotEmpty()) {
            listing.touchComponent(key)
            preview.holdFields(key, shown, after, timed)
        }

        if (unkeyed.isEmpty()) return
        val updated = ComponentFields.copy(after, base, unkeyed) ?: return
        attachments.write(key, updated, entry.enabled, mergeKey ?: "comp-${key.storageKey()}")
    }

    /** Whether [address] is enabled in the animation at the playhead. */
    fun isBoneShown(address: SceneAddress, baseEnabled: Boolean = true): Boolean {
        timeline.observeKeys()
        preview.visibility(address)?.let { return it }
        val frame = sampled()
        if (frame !== animation) return frame.nodes.firstOrNull { it.targetAddress() == address && it.property == NodeTrackProperty.ENABLED }
            ?.enabledAt(time) ?: baseEnabled
        val track = tracks.propertyOf(boneId(address, NodeTrackProperty.ENABLED))?.takeIf { it.isKeyed() }
            ?: return baseEnabled
        @Suppress("UNCHECKED_CAST") return (track as AnimProperty<Float>).valueAt(timeline.currentTime) >= 0.5f
    }

    fun keyBoneShown(address: SceneAddress, shown: Boolean, baseEnabled: Boolean = true) {
        if (!isRecording) return
        listing.touchBone(address)
        val id = boneId(address, NodeTrackProperty.ENABLED)
        val track = tracks.propertyOf(id) ?: return
        if (timeline.isLocked(track)) return
        preview.releaseVisibility(address)
        recorder.record(id, floatArrayOf(shown.channel()), floatArrayOf(isBoneShown(address, baseEnabled).channel()))
    }

    /** Whether [field] of [key] has keys. */
    fun isAnimated(key: AnimationComponentKey, field: String): Boolean {
        timeline.observeKeys()
        return colors.paths(key, field).any { tracks.propertyOf(fieldId(key, it)).isKeyed() }
    }

    /** Reveals and pins [field] of component [key] on the timeline. */
    fun focusField(key: AnimationComponentKey, field: String) {
        listing.touchComponent(key)
        colors.paths(key, field).forEach { listing.pin(fieldId(key, it)) }
        listing.applyListing()
    }

    /**
     * Returns the timeline-driven [VfxDrivenValue] for [field] of [key], or null when [field] has
     * no visible keyed curves on the timeline.
     */
    fun drivenValue(key: AnimationComponentKey, field: String, baseSpec: Any): VfxDrivenValue? {
        timeline.observeKeys()
        fun keyed(path: String, index: Int): Boolean {
            val curve = tracks.propertyOf(fieldId(key, path))?.curves?.getOrNull(index) ?: return false
            return curve.isVisible && curve.keyframes.isNotEmpty()
        }
        val channels = colors.active(key, field, ::keyed)
            ?: tracks.propertyOf(fieldId(key, field))?.curves?.indices?.filterTo(mutableSetOf()) { keyed(field, it) }
            ?: return null
        if (channels.isEmpty()) return null
        val shown = shownSpec(key, baseSpec)
        val values = ComponentFields.read(shown, field) ?: return null
        return VfxDrivenValue(values, channels, recording = isRecording) { changes ->
            if (isRecording) {
                val next = values.copyOf()
                for ((channel, value) in changes) if (channel in next.indices) next[channel] = value
                keyField(key, field, next, values)
            } else {
                listing.touchComponent(key)
                preview.holdChannels(key, field, changes.filterKeys { it in values.indices })
            }
        }
    }

    fun toggle(key: AnimationComponentKey, field: String) {
        val shown = componentEntry(key)?.let { shownSpec(key, it.spec) }
        val paths = colors.paths(key, field)
        val animated = paths.filter { tracks.propertyOf(fieldId(key, it)).isKeyed() }
        document.history.transaction {
            for (path in animated.ifEmpty { paths }) {
                val values = shown?.let { ComponentFields.read(it, path) }
                val step = shown?.let { ComponentFields.readDiscrete(it, path) }
                if (recorder.toggle(fieldId(key, path), values, step)) preview.releaseField(key, path)
            }
        }
    }

    /** Whether [address] has held pose or visibility edits waiting at the playhead. */
    fun hasHeldBone(address: SceneAddress): Boolean {
        if (preview.visibility(address) != null) return true
        val held = preview.bone(address) ?: return false
        return PoseParts.any { property ->
            val keyed = keyedValue(address, property)
            val heldValue = when (property) {
                NodeTrackProperty.POSITION -> held.position
                NodeTrackProperty.ROTATION -> held.rotation.eulerDegreesXyz(keyed)
                NodeTrackProperty.SCALE -> held.scale
                NodeTrackProperty.ENABLED, NodeTrackProperty.WEIGHTS -> Vec3f.ZERO
            }
            abs(heldValue.x - keyed.x) > EPSILON || abs(heldValue.y - keyed.y) > EPSILON || abs(heldValue.z - keyed.z) > EPSILON
        }
    }

    fun hasHeldComponent(key: AnimationComponentKey) = preview.hasComponent(key)

    fun beginEditGesture() = document.beginGesture()

    fun endEditGesture() = document.endGesture()

    /** Axis changes restart from the gesture's original keys and unrecorded preview values. */
    fun restartEditGesture() {
        document.cancelGesture()
        document.beginGesture()
    }

    /** Keys [value] for [field] at the playhead, in the channels it changes; [shown] is what it held before. */
    fun keyField(key: AnimationComponentKey, field: String, value: FloatArray, shown: FloatArray) {
        if (!timeline.isRecording) return
        listing.touchComponent(key)
        document.history.transaction {
            colors.record(key, field, value, shown) { path, next, previous ->
                if (recorder.record(fieldId(key, path), next, previous)) preview.releaseField(key, path)
            }
        }
    }

    fun isBoneAnimated(address: SceneAddress, property: NodeTrackProperty): Boolean {
        timeline.observeKeys()
        return tracks.propertyOf(boneId(address, property)).isKeyed()
    }

    /** True when any transform or visibility track on [address] currently has keyframes in this animation. */
    fun isBoneAnimated(address: SceneAddress): Boolean =
        PoseParts.any { isBoneAnimated(address, it) } || isBoneAnimated(address, NodeTrackProperty.ENABLED)

    fun toggleBone(address: SceneAddress, property: NodeTrackProperty) {
        listing.touchBone(address)
        val values = if (property == NodeTrackProperty.ENABLED) {
            floatArrayOf(if (isBoneShown(address)) 1f else 0f)
        } else {
            val current = boneValue(address, property)
            tracks.propertyOf(boneId(address, property))?.channelsFor(current, time) ?: return
        }
        if (!recorder.toggle(boneId(address, property), values)) return
        if (property == NodeTrackProperty.ENABLED) {
            preview.releaseVisibility(address)
        } else if (!hasHeldBone(address)) {
            preview.releaseBone(address)
        }
    }

    /** Where the animation has [property] of [address] at the playhead: what is held there, what its keys say, or rest. */
    fun boneValue(address: SceneAddress, property: NodeTrackProperty): Vec3f {
        val held = preview.bone(address)
        if (held != null) when (property) {
            NodeTrackProperty.POSITION -> return held.position
            NodeTrackProperty.ROTATION -> return held.rotation.eulerDegreesXyz(keyedValue(address, property))
            NodeTrackProperty.SCALE -> return held.scale
            else -> Unit
        }
        return keyedValue(address, property)
    }

    fun rest(address: SceneAddress, property: NodeTrackProperty) =
        tracks.restValue(address, property) ?: Vec3f(property.rest, property.rest, property.rest)

    /** What the keys of [property] of [address] say at the playhead, or rest, whatever is held over them. */
    private fun keyedValue(address: SceneAddress, property: NodeTrackProperty): Vec3f {
        timeline.observeKeys()
        val time = timeline.currentTime
        val rest = rest(address, property)
        val frame = sampled()
        if (frame !== animation) return frame.nodes.firstOrNull { it.targetAddress() == address && it.property == property }
            ?.valueAt(time) ?: rest
        val track = tracks.propertyOf(boneId(address, property)) ?: return rest
        @Suppress("UNCHECKED_CAST") return (track as AnimProperty<Vec3f>).valueAt(time)
    }

    fun bonePose(address: SceneAddress): BonePoseOffset = BonePoseOffset(
        boneValue(address, NodeTrackProperty.POSITION),
        eulerRotationXyz(boneValue(address, NodeTrackProperty.ROTATION)),
        boneValue(address, NodeTrackProperty.SCALE),
    )

    /** An edit of [property] of [address]: keyed while the timeline records, held until the playhead moves otherwise. */
    fun editBone(address: SceneAddress, property: NodeTrackProperty, value: Vec3f) {
        val pose = bonePose(address)
        val edited = when (property) {
            NodeTrackProperty.POSITION -> pose.copy(position = value)
            NodeTrackProperty.ROTATION -> pose.copy(rotation = eulerRotationXyz(value))
            NodeTrackProperty.SCALE -> pose.copy(scale = value)
            else -> pose
        }
        if (timeline.isRecording) keyPose(address, edited) else holdBone(address, edited)
    }

    /** Records the changed channels of a pose as one undo step. */
    fun keyPose(address: SceneAddress, pose: BonePoseOffset) {
        if (!isRecording) return
        document.history.transaction {
            keyBone(address, NodeTrackProperty.POSITION, pose.position)
            val keyedRotation = keyedValue(address, NodeTrackProperty.ROTATION)
            val turned = eulerRotationXyz(keyedRotation)
            if (abs(turned.dot(pose.rotation)) < SAME_TURN) {
                keyBone(address, NodeTrackProperty.ROTATION, pose.rotation.eulerDegreesXyz(keyedRotation))
            }
            if (!address.isScene) keyBone(address, NodeTrackProperty.SCALE, pose.scale)
        }
        if (!hasHeldBone(address)) preview.releaseBone(address)
    }

    /** Shows or hides [address]: keyed while the timeline records, held until the playhead moves otherwise. */
    fun editBoneShown(address: SceneAddress, shown: Boolean, baseEnabled: Boolean = true) {
        if (timeline.isRecording) return keyBoneShown(address, shown, baseEnabled)
        listing.touchBone(address)
        preview.holdVisibility(address, shown)
    }

    fun holdBone(address: SceneAddress, pose: BonePoseOffset) {
        listing.touchBone(address)
        preview.holdBone(address, pose)
    }

    fun withHeldAnimation(asset: AnimationAsset) = preview.apply(asset)

    fun evaluate(playback: SceneAnimationPlayback, root: SceneObject, data: Map<String, Float>) {
        val asset = animation
        playback.seek(root, asset, time, data, withHeldAnimation(asset), elapsed = elapsed)
        evaluateAudio(playback, root)
    }

    fun evaluateAudio(playback: SceneAnimationPlayback, root: SceneObject) {
        playback.audio.update(root, animation, time, timeline.isPlaying, timeline.playbackSpeed.value,
            seek = timeline.seekGeneration != lastSeek, blend = playback.blend, loops = (timeline.loopCount - lastLoop).coerceAtLeast(0),
            previewView = previewView, audible = audio::audible)
        lastSeek = timeline.seekGeneration
        lastLoop = timeline.loopCount
    }

    fun keyBone(address: SceneAddress, property: NodeTrackProperty, value: Vec3f) {
        if (!timeline.isRecording) return
        listing.touchBone(address)
        val track = tracks.propertyOf(boneId(address, property)) ?: return
        recorder.record(track.id, track.channelsFor(value, time), track.channelsFor(keyedValue(address, property), time))
    }

    fun keyPicked(path: List<String>, picked: AnimationComponentKey?, parts: KeyParts = KeyParts.ALL,
                  sceneMotion: Boolean = false, external: SceneAddress? = null) {
        val entry = picked?.let { componentEntry(it) }
        val nodeAddress = when {
            entry != null -> null
            external != null -> external
            sceneMotion -> SceneAddress.scene()
            path.isNotEmpty() -> addressFor(path)
            else -> null
        }
        val steps = mutableMapOf<String, DiscreteValue>()
        val keys: List<Pair<AnimProperty<*>, FloatArray?>> = when {
            entry != null -> {
                listing.touchComponent(entry.key)
                val shown = shownSpec(entry.key, entry.spec)
                ComponentFields.animatable(shown).filter { field -> parts.covers(field.name) }
                    .flatMap { colors.project(entry.key, it) }.mapNotNull { field ->
                        tracks.propertyOf(fieldId(entry.key, field.name))?.let {
                            if (field.discrete != null) steps[it.id] = field.discrete
                            it to field.values
                        }
                    }
            }

            nodeAddress != null -> {
                listing.touchBone(nodeAddress)
                PoseParts.filter(parts::covers).mapNotNull { property ->
                    val value = boneValue(nodeAddress, property)
                    tracks.propertyOf(boneId(nodeAddress, property))?.let { it to it.channelsFor(value, time) }
                }
            }

            else -> emptyList()
        }
        recorder.keyPicked(keys, steps)
        if (nodeAddress != null && !hasHeldBone(nodeAddress)) preview.releaseBone(nodeAddress)
    }

    private companion object {
        /** How alike two turns are, as the cosine of half the angle between them, for them to count as the same. */
        private const val SAME_TURN = 0.99999f
        private const val MIN_DURATION = 0.1f
    }
}

/** What of a bone is its pose: what the gizmo moves and the bone fields key, its visibility apart. */
internal val PoseParts = listOf(NodeTrackProperty.POSITION, NodeTrackProperty.ROTATION, NodeTrackProperty.SCALE)

/** Whether these parts take the pose part [property] of a bone. */
private fun KeyParts.covers(property: NodeTrackProperty): Boolean = when (this) {
    KeyParts.LOCATION -> property == NodeTrackProperty.POSITION
    KeyParts.ROTATION -> property == NodeTrackProperty.ROTATION
    KeyParts.SCALE -> property == NodeTrackProperty.SCALE
    KeyParts.ALL -> true
}

/** Whether these parts take the component field [name]; everything means all animatable fields. */
private fun KeyParts.covers(name: String): Boolean = when (this) {
    KeyParts.LOCATION -> name == "offset"
    KeyParts.ROTATION -> name == "rotation"
    KeyParts.SCALE -> name == "scale"
    KeyParts.ALL -> true
}
