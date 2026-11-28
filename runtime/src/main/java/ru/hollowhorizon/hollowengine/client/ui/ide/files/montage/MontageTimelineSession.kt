package ru.hollowhorizon.hollowengine.client.ui.ide.files.montage

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.ui.ide.componentLabel
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeMontageDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.TogglePropertyType
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.toEditor
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.toStored
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.*
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.PlaybackLanes
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.PlaybackParts
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.PlaybackPick
import ru.hollowhorizon.hollowengine.client.ui.inspector.ComponentLabels
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.colliders.Collider
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.sounds.Sound
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanel
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.eulerDegreesXyz
import ru.hollowhorizon.hollowengine.common.utils.math.eulerRotationXyz
import ru.hollowhorizon.hollowengine.common.vfx.VfxComponent
import ru.hollowhorizon.hollowengine.common.vfx.VfxKey
import ru.hollowhorizon.hollowengine.common.vfx.VfxTrackCurve
import java.util.*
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

internal data class MontageComponentKey(
    val path: List<ScenePathSegment>,
    val id: UUID,
) {
    fun boneName(): String? = path.lastOrNull()?.name

    fun pathKey(): String = path.joinToString("/") { "${it.name}#${it.occurrence}" }

    fun storageKey(): String = "${pathKey()}|$id"
}

internal data class MontageComponentEntry(
    val key: MontageComponentKey,
    val spec: Any,
    val enabled: Boolean,
    val owned: Boolean,
)

/** What the author picked on the montage's timeline. */
internal sealed interface MontagePick {
    data class Clip(val id: String) : MontagePick
    data class Playback(val pick: PlaybackPick) : MontagePick
    data class Component(val key: MontageComponentKey) : MontagePick
}

internal class MontageTimelineSession(
    private val document: HollowIdeMontageDocument,
    private val sceneRoot: () -> SceneObject?,
) : TrackListing {
    val timeline = TimelineController(document.history)

    /** The clips of the preview model, by name, with how long each is. */
    var clips: () -> Map<String, Float> = { emptyMap() }

    /** Told when the author picks a block or a marker, or lets go of it. */
    var onPick: ((MontagePick?) -> Unit)? = null

    val clipLane = SegmentLane("clips", montageText("lane_clips"), arranged = true, exclusive = true)

    /** The events and sections of the montage, on lanes of their own. */
    val playback = PlaybackLanes(
        read = { PlaybackParts(montage.events, montage.sections) },
        duration = { montage.duration },
        edit = { label, mergeKey, change ->
            document.edit(mergeKey = mergeKey, label = UndoLabel(label)) { montage ->
                change(PlaybackParts(montage.events, montage.sections)).let {
                    montage.copy(
                        events = it.events, sections = it.sections
                    )
                }
            }
        },
    )
    private val windows = HashMap<MontageComponentKey, SegmentLane>()
    private val fieldTargets = HashMap<String, Pair<MontageComponentKey, String>>()

    /** Fields the author asked to animate, as property ids; with keys or without. */
    private val pinned = LinkedHashSet<String>()
    private val hidden = HashSet<String>()

    /** What the author picked in the scene at some point, as group keys, so its rows stay until closed. */
    private val touched = LinkedHashSet<String>()

    /** What is selected in the scene now, as group keys, or the key of a lane picked there. */
    private var selection: Set<String> = emptySet()
    private var pickedGroup: String? = null
    private var onlySelectedState by mutableStateOf(false)

    override var onlySelected: Boolean
        get() = onlySelectedState
        set(value) {
            onlySelectedState = value
            applyListing()
        }

    /*
     * What the author changed in the preview without recording keys: shown over the tracks until the playhead moves
     * or the timeline plays, when the tracks have the say again, as in any animation editor. Keys put it in for good.
     */
    private val heldBones = mutableStateMapOf<String, BonePoseOffset>()
    private val heldVisibility = mutableStateMapOf<String, Boolean>()
    private val heldFields = mutableStateMapOf<MontageComponentKey, Pair<Any, Set<String>>>()
    private var heldAt by mutableStateOf(Float.NaN)

    private val holding: Boolean get() = !timeline.isPlaying && abs(timeline.currentTime - heldAt) <= EPSILON

    private val heldEdits = HeldEdits(
        document.history,
        read = { Held(heldBones.toMap(), heldVisibility.toMap(), heldFields.toMap()) },
        write = { held ->
            heldBones.clear()
            heldBones.putAll(held.bones)
            heldVisibility.clear()
            heldVisibility.putAll(held.visibility)
            heldFields.clear()
            heldFields.putAll(held.fields)
        },
        isCurrent = { holding },
    )

    private data class Held(
        val bones: Map<String, BonePoseOffset>,
        val visibility: Map<String, Boolean>,
        val fields: Map<MontageComponentKey, Pair<Any, Set<String>>>,
    )

    private var suppressCommit = false
    private var builtFor = -1
    private var builtScene: Any? = null
    private var signature: List<Any> = emptyList()

    private val montage: Montage get() = document.montage

    val time: Float get() = timeline.currentTime

    val isRecording: Boolean get() = timeline.isRecording

    init {
        timeline.onChanged = {
            commit()
            applyListing()
        }
        timeline.onTimeChanged = ::letGo
        timeline.onHideProperty = { property ->
            pinned -= property.id
            hidden += property.id
            applyListing()
        }
        timeline.onHideGroup = { group ->
            close(group)
            applyListing()
        }
        timeline.onHideLane = { lane -> lane.isListed = false }

        clipLane.isListed = montage.clips.isNotEmpty()
        clipLane.onEdit = ::clipMoved
        clipLane.onSelect = { segment -> onPick?.invoke(segment?.let { MontagePick.Clip(it.id) }) }
        clipLane.menu = ::clipMenu
        playback.onPick = { pick -> onPick?.invoke(pick?.let(MontagePick::Playback)) }
        timeline.listing = this
        timeline.lanes += clipLane
        timeline.lanes += playback.lanes
        timeline.advance = playback::advance
    }

    /** The group of each component and bone, by the key [touched] keeps it under. */
    private val groupKeys = HashMap<TrackGroup, String>()

    /** Builds the tracks again when what they stand for changed under the timeline; the blocks always follow. */
    fun sync(sceneKey: Any? = builtScene) {
        if (builtFor == document.revision && builtScene === sceneKey) return
        builtFor = document.revision
        builtScene = sceneKey
        timeline.workAreaEnd = montage.duration.coerceAtLeast(MIN_DURATION)
        val entries = componentEntries()
        if (signatureOf(entries) != signature || timeline.groups.isEmpty()) load(entries) else refreshSegments()
    }

    fun load(entries: List<MontageComponentEntry> = componentEntries()) {
        val picked = timeline.selectedKeyframes.mapNotNull { key ->
            val property = timeline.propertyOf(key) ?: return@mapNotNull null
            Triple(property.id, property.curves.indexOfFirst { curve -> curve.keyframes.any { it === key } }, key.time)
        }
        suppressCommit = true
        timeline.groups.clear()
        windows.clear()
        groupKeys.clear()
        fieldTargets.clear()

        entries.forEach { entry ->
            val path = listOf(componentGroupLabel(entry.key, entry.spec))
            val group = timeline.group(path)
            groupKeys[group] = componentKey(entry.key)
            if (entry.owned) group.lanes += windowLane(entry.key)
            ComponentFields.animatable(entry.spec).forEach { field ->
                val propertyId = fieldId(entry.key, field.name)
                fieldTargets[propertyId] = entry.key to field.name
                val property = timeline.addProperty(path, buildProperty(propertyId, field))
                fill(
                    property,
                    montage.tracks.firstOrNull {
                        it.path == entry.key.path && it.componentId == entry.key.id && ComponentFields.fieldName(
                            entry.spec,
                            it.property
                        ) == field.name
                    }?.curves,
                )
            }
        }

        bonesShown().forEach { bone -> addBone(bone) }

        if (montage.clips.isNotEmpty()) {
            val path = listOf(montageText("group_weights"))
            montage.clips.forEach { clip ->
                val property = timeline.addProperty(
                    path, AnimProperty(
                        weightId(clip.id), clip.animation, FloatPropertyType(clip.animation, ChannelBounds(0f, 1f)), 1f
                    )
                )
                fill(property, listOf(VfxTrackCurve(0, true, clip.weight.map { it.copy(time = it.time + clip.start) })))
            }
        }

        signature = signatureOf(entries)
        builtFor = document.revision
        suppressCommit = false
        refreshSegments()
        applyListing()

        val again = picked.mapNotNull { (id, channel, time) ->
            propertyOf(id)?.curves?.getOrNull(channel)?.keyAt(time)
        }
        timeline.selectedKeyframes.clear()
        timeline.selectedKeyframes.addAll(again)
    }

    fun componentEntries(rootOverride: SceneObject? = sceneRoot()): List<MontageComponentEntry> {
        val entries = ArrayList<MontageComponentEntry>()
        val ownedKeys = HashSet<MontageComponentKey>()
        val root = rootOverride?.takeUnless { it.isRemoved || it.scene.isClosed }

        for (sceneOp in montage.sceneOps) {
            val op = sceneOp.op as? PrefabOp.SetComponent ?: continue
            val key = MontageComponentKey(op.path, op.id)
            if (!ownedKeys.add(key)) continue
            val value = root?.let { PrefabEvaluator.readComponentResolvingSelf(op.component, it) }
                ?: runCatching { SceneComponentData.readPrefab(op.component) }.getOrNull() ?: continue
            if (ComponentDescriptorRegistry.descriptorOrNull(value.data::class) == null) continue
            entries += MontageComponentEntry(key, value.data, value.enabled, owned = true)
        }

        if (root != null) {
            fun walk(node: SceneObject, path: List<ScenePathSegment>) {
                if (node.isRemoved) return
                for ((id, spec) in node.persistedComponents()) {
                    if (isHiddenComponent(spec)) continue
                    val key = MontageComponentKey(path, id)
                    if (key in ownedKeys) continue
                    entries += MontageComponentEntry(
                        key = key,
                        spec = spec,
                        enabled = node.persistedComponentEnabled(id),
                        owned = false,
                    )
                }
                for (child in node.physicalChildren) {
                    if (child.isRemoved || child.isSynthetic || !child.isPersistent) continue
                    walk(child, path + ScenePathSegment(child.name, child.importedOccurrence ?: 1))
                }
            }
            walk(root, emptyList())
        }
        return entries
    }

    fun componentEntry(key: MontageComponentKey, rootOverride: SceneObject? = sceneRoot()): MontageComponentEntry? =
        componentEntries(rootOverride).firstOrNull { it.key == key }

    fun keyedSpec(key: MontageComponentKey, base: Any): Any {
        val matching = montage.tracks.filter { it.path == key.path && it.componentId == key.id }
        return matching.fold(base) { current, track ->
            ComponentFields.drive(current, track.property, timeline.currentTime, track, 1f) ?: current
        }
    }

    fun shownSpec(key: MontageComponentKey, base: Any): Any {
        val keyed = keyedSpec(key, base)
        if (!holding) return keyed
        val (heldSpec, heldNames) = heldFields[key] ?: return keyed
        return ComponentFields.copy(heldSpec, keyed, heldNames) ?: keyed
    }

    fun ownsComponent(key: MontageComponentKey): Boolean =
        montage.sceneOps.any { (it.op as? PrefabOp.SetComponent)?.let { op -> op.path == key.path && op.id == key.id } == true }

    fun ownedSceneOp(key: MontageComponentKey): MontageSceneOp? =
        montage.sceneOps.firstOrNull { (it.op as? PrefabOp.SetComponent)?.let { op -> op.path == key.path && op.id == key.id } == true }

    fun addComponent(path: List<ScenePathSegment>, spec: Any): MontageComponentKey? {
        val data = SceneComponentData.encode(spec, enabled = true) ?: return null
        val id = UUID.randomUUID()
        val key = MontageComponentKey(path, id)
        document.edit(label = UndoLabel("hollowengine.gui.rig_editor.attach")) { montage ->
            val op = MontageSceneOp(PrefabOp.SetComponent(path, id, data))
            montage.copy(sceneOps = montage.sceneOps + op)
        }
        touchComponent(key)
        return key
    }

    fun removeComponent(key: MontageComponentKey) {
        document.edit(label = UndoLabel(montageKey("remove_attachment"))) { montage ->
            montage.copy(
                sceneOps = montage.sceneOps.filterNot {
                    val op = it.op as? PrefabOp.SetComponent ?: return@filterNot false
                    op.path == key.path && op.id == key.id
                },
                tracks = montage.tracks.filterNot { it.path == key.path && it.componentId == key.id },
            )
        }
        heldFields.remove(key)
    }

    fun editComponentSpec(
        key: MontageComponentKey,
        entry: MontageComponentEntry,
        after: Any,
        mergeKey: String? = null,
    ) {
        val shown = shownSpec(key, entry.spec)
        val changed = if (after == shown) emptyList() else ComponentFields.changed(shown, after)
        if (changed.isEmpty()) return

        val animatable = ComponentFields.animatable(shown).mapTo(HashSet()) { it.name }
        val timed = changed.filter { it in animatable && (isRecording || isAnimated(key, it)) }
        if (isRecording) {
            val keyed = keyedSpec(key, entry.spec)
            timed.forEach { field ->
                val value = ComponentFields.read(after, field) ?: return@forEach
                val was = ComponentFields.read(keyed, field) ?: return@forEach
                keyField(key, field, value, was)
            }
        } else if (timed.isNotEmpty()) {
            holdFields(key, after, timed)
        }

        val unkeyed = changed - timed.toSet()
        if (unkeyed.isEmpty()) return
        val updated = ComponentFields.copy(after, entry.spec, unkeyed) ?: return
        val encoded = SceneComponentData.encode(updated, entry.enabled) ?: return

        document.edit(mergeKey = mergeKey ?: "comp-${key.storageKey()}") { montage ->
            val replaced = montage.sceneOps.any {
                val op = it.op as? PrefabOp.SetComponent ?: return@any false
                op.path == key.path && op.id == key.id
            }
            val ops = if (replaced) {
                montage.sceneOps.map { sceneOp ->
                    val op = sceneOp.op as? PrefabOp.SetComponent
                    if (op != null && op.path == key.path && op.id == key.id) {
                        sceneOp.copy(op = op.copy(component = encoded))
                    } else sceneOp
                }
            } else {
                montage.sceneOps + MontageSceneOp(PrefabOp.SetComponent(key.path, key.id, encoded))
            }
            montage.copy(sceneOps = ops)
        }
    }

    private fun addBone(bone: String) {
        val path = listOf("${montageText("bone")} ($bone)")
        val group = timeline.group(path)
        groupKeys[group] = boneKey(bone)
        MontageBoneProperty.entries.forEach { property ->
            val rest = property.rest
            val id = boneId(bone, property)
            val name = montageText("bone_${property.name.lowercase()}")
            val track = timeline.addProperty(
                path,
                when (property) {
                    MontageBoneProperty.VISIBLE -> AnimProperty(id, name, TogglePropertyType, rest)
                    MontageBoneProperty.ROTATION -> AnimProperty(
                        id, name, RotationPropertyType(RotationMode.EULER), Vec3f(rest, rest, rest)
                    )

                    else -> AnimProperty(id, name, TranslationPropertyType(), Vec3f(rest, rest, rest))
                },
            )
            fill(track, montage.bones.firstOrNull { it.bone == bone && it.property == property }?.curves)
        }
    }

    /** Whether the montage draws [bone] at the playhead. */
    fun isBoneShown(bone: String): Boolean {
        if (holding) heldVisibility[bone]?.let { return it }
        val track = propertyOf(boneId(bone, MontageBoneProperty.VISIBLE)) ?: return true
        @Suppress("UNCHECKED_CAST") return (track as AnimProperty<Float>).valueAt(timeline.currentTime) >= 0.5f
    }

    /** Keys whether [bone] is drawn at the playhead. */
    fun keyBoneShown(bone: String, shown: Boolean) {
        if (!timeline.isRecording) return
        touchBone(bone)
        val track = propertyOf(boneId(bone, MontageBoneProperty.VISIBLE)) ?: return
        heldVisibility.remove(bone)
        val was = if (isBoneShown(bone)) 1f else 0f
        val now = if (shown) 1f else 0f
        if (was == now) return
        pinned += track.id
        hidden -= track.id
        timeline.recordKeys(track, mapOf(0 to now), floatArrayOf(was))
        commit()
        applyListing()
    }

    /** Opens [lane], picked in the scene in place of a bone, as what is selected now. */
    fun selectLane(lane: SegmentLane) {
        pickedGroup = null
        selection = setOf(laneKey(lane))
        lane.isListed = true
        applyListing()
    }

    /** Opens the rows of what is selected in the scene: [path], or the root, and [components] on it. */
    fun select(
        path: List<ScenePathSegment>,
        components: Collection<MontageComponentKey>,
        selectedComponent: MontageComponentKey? = null,
    ) {
        val bone = path.lastOrNull()?.name
        pickedGroup = selectedComponent?.let(::componentKey) ?: bone?.let(::boneKey)
        selection = components.mapTo(listOfNotNull(bone?.let(::boneKey)).toMutableSet()) { componentKey(it) }
        bone?.let(::touchBone)
        components.forEach(::touchComponent)
        applyListing()
    }

    override fun showAll() {
        hidden.clear()
        timeline.lanes.forEach { it.isListed = true }
        timeline.relistChannels()
        onlySelected = false
    }

    override fun hideUnselected() {
        timeline.groups.filter { group -> groupKeys[group]?.let { it !in selection } == true }.forEach(::close)
        timeline.lanes.filter { laneKey(it) !in selection }.forEach { it.isListed = false }
        applyListing()
    }

    /** Takes the rows of [group] off the list, keys and all, until the author picks it again. */
    private fun close(group: TrackGroup) {
        groupKeys[group]?.let(touched::remove)
        group.allProperties().forEach { property ->
            pinned -= property.id
            hidden += property.id
        }
    }

    /** Keeps the rows of [key] on the timeline, now that the author picked it. */
    fun touchComponent(key: MontageComponentKey) {
        touch(componentKey(key))
    }

    /** Keeps the rows of [bone] on the timeline, now that the author picked it, building them the first time. */
    fun touchBone(bone: String) {
        if (groupKeys.values.none { it == boneKey(bone) }) addBone(bone)
        touch(boneKey(bone))
    }

    /** Keeps the group under [key] on the timeline, and brings back the tracks of it the author had closed. */
    private fun touch(key: String) {
        val group = groupKeys.entries.firstOrNull { it.value == key }?.key
        val reopened = group?.allProperties()?.any { hidden.remove(it.id) } == true
        if (touched.add(key) || reopened) applyListing()
    }

    /** Whether [field] of [key] has keys. */
    fun isAnimated(key: MontageComponentKey, field: String): Boolean = propertyOf(fieldId(key, field)).isKeyed()

    /**
     * Starts animating [field], with a key at the playhead holding what it is now, so it is written by the
     * timeline from then on; or, when it is animated, takes its keys away and lets the authored value back.
     */
    fun toggle(key: MontageComponentKey, field: String) {
        val shown = componentEntry(key)?.let { shownSpec(key, it.spec) }
        val values = shown?.let { ComponentFields.read(it, field) }
        toggle(fieldId(key, field), values)
        if (isAnimated(key, field)) releaseField(key, field)
    }

    /** Whether [bone] has held pose or visibility edits waiting at the playhead. */
    fun hasHeldBone(bone: String): Boolean {
        if (!holding) return false
        if (bone in heldVisibility) return true
        val held = heldBones[bone] ?: return false
        return PoseParts.any { property ->
            val heldValue = when (property) {
                MontageBoneProperty.POSITION -> held.position
                MontageBoneProperty.ROTATION -> held.rotation.eulerDegreesXyz()
                MontageBoneProperty.SCALE -> held.scale
                MontageBoneProperty.VISIBLE -> Vec3f.ZERO
            }
            val keyed = keyedValue(bone, property)
            abs(heldValue.x - keyed.x) > EPSILON ||
                abs(heldValue.y - keyed.y) > EPSILON ||
                abs(heldValue.z - keyed.z) > EPSILON
        }
    }

    /** Whether component [key] has held animatable field edits waiting at the playhead. */
    fun hasHeldComponent(key: MontageComponentKey): Boolean = holding && key in heldFields

    fun beginEditGesture() = document.beginGesture()

    fun endEditGesture() = document.endGesture()

    /** Keys [value] for [field] at the playhead, in the channels it changes; [shown] is what it held before. */
    fun keyField(key: MontageComponentKey, field: String, value: FloatArray, shown: FloatArray) {
        if (!timeline.isRecording) return
        touchComponent(key)
        val track = propertyOf(fieldId(key, field)) ?: return
        releaseField(key, field)
        val changes = value.indices.filter { abs(value[it] - shown.getOrElse(it) { 0f }) > KEY_EPSILON }
            .associateWith { value[it] }
        if (changes.isEmpty()) return
        pinned += track.id
        hidden -= track.id
        timeline.recordKeys(track, changes, shown)
        commit()
        applyListing()
    }

    fun isBoneAnimated(bone: String, property: MontageBoneProperty): Boolean =
        propertyOf(boneId(bone, property)).isKeyed()

    fun toggleBone(bone: String, property: MontageBoneProperty) {
        touchBone(bone)
        val values = if (property == MontageBoneProperty.VISIBLE) {
            floatArrayOf(if (isBoneShown(bone)) 1f else 0f)
        } else {
            val current = boneValue(bone, property)
            floatArrayOf(current.x, current.y, current.z)
        }
        toggle(boneId(bone, property), values)
        if (property == MontageBoneProperty.VISIBLE && isBoneAnimated(bone, property)) {
            heldVisibility.remove(bone)
        } else if (!hasHeldBone(bone)) {
            heldBones.remove(bone)
        }
    }

    /** Where the montage has [property] of [bone] at the playhead: what is held there, what its keys say, or the rest. */
    fun boneValue(bone: String, property: MontageBoneProperty): Vec3f {
        val held = heldBones[bone]?.takeIf { holding }
        if (held != null) when (property) {
            MontageBoneProperty.POSITION -> return held.position
            MontageBoneProperty.ROTATION -> return held.rotation.eulerDegreesXyz()
            MontageBoneProperty.SCALE -> return held.scale
            else -> Unit
        }
        return keyedValue(bone, property)
    }

    /** What the keys of [property] of [bone] say at the playhead, or the rest, whatever is held over them. */
    private fun keyedValue(bone: String, property: MontageBoneProperty): Vec3f {
        val rest = Vec3f(property.rest, property.rest, property.rest)
        val track = propertyOf(boneId(bone, property)) ?: return rest
        @Suppress("UNCHECKED_CAST") return (track as AnimProperty<Vec3f>).valueAt(timeline.currentTime)
    }

    fun bonePose(bone: String): BonePoseOffset = BonePoseOffset(
        boneValue(bone, MontageBoneProperty.POSITION),
        eulerRotationXyz(boneValue(bone, MontageBoneProperty.ROTATION)),
        boneValue(bone, MontageBoneProperty.SCALE),
    )

    /** An edit of [property] of [bone]: keyed while the timeline records, held until the playhead moves otherwise. */
    fun editBone(bone: String, property: MontageBoneProperty, value: Vec3f) {
        val pose = bonePose(bone)
        val edited = when (property) {
            MontageBoneProperty.POSITION -> pose.copy(position = value)
            MontageBoneProperty.ROTATION -> pose.copy(rotation = eulerRotationXyz(value))
            MontageBoneProperty.SCALE -> pose.copy(scale = value)
            else -> pose
        }
        if (timeline.isRecording) keyPose(bone, edited) else holdBone(bone, edited)
    }

    /**
     * Keys [pose] of [bone] at the playhead in the parts it differs from the keys there, what was held of the bone
     * included, and lets go of the hold, so the keys show.
     */
    fun keyPose(bone: String, pose: BonePoseOffset) {
        keyBone(bone, MontageBoneProperty.POSITION, pose.position)
        val turned = eulerRotationXyz(keyedValue(bone, MontageBoneProperty.ROTATION))
        if (abs(turned.dot(pose.rotation)) < SAME_TURN) {
            keyBone(bone, MontageBoneProperty.ROTATION, pose.rotation.eulerDegreesXyz())
        }
        keyBone(bone, MontageBoneProperty.SCALE, pose.scale)
        heldBones.remove(bone)
    }

    /** Shows or hides [bone]: keyed while the timeline records, held until the playhead moves otherwise. */
    fun editBoneShown(bone: String, shown: Boolean) {
        if (timeline.isRecording) return keyBoneShown(bone, shown)
        touchBone(bone)
        beginHold()
        heldEdits.record { heldVisibility[bone] = shown }
    }

    /** Holds [pose] of [bone] at the playhead while keys are not recorded. */
    fun holdBone(bone: String, pose: BonePoseOffset) {
        touchBone(bone)
        beginHold()
        heldEdits.record { heldBones[bone] = pose }
    }

    /** Holds [names] of [spec] at [key] at the playhead over what the tracks write. */
    fun holdFields(key: MontageComponentKey, spec: Any, names: Collection<String>) {
        touchComponent(key)
        beginHold()
        heldEdits.record { heldFields[key] = spec to (heldFields[key]?.second.orEmpty() + names) }
    }

    /** [montage] with any held bones and component fields at the playhead applied for preview playback. */
    fun withHeldMontage(montage: Montage): Montage {
        if (!holding) return montage
        var result = montage
        if (heldBones.isNotEmpty() || heldVisibility.isNotEmpty()) {
            val held = heldBones.flatMap { (bone, pose) ->
                listOf(
                    fixedTrack(bone, MontageBoneProperty.POSITION, pose.position),
                    fixedTrack(bone, MontageBoneProperty.ROTATION, pose.rotation.eulerDegreesXyz()),
                    fixedTrack(bone, MontageBoneProperty.SCALE, pose.scale),
                )
            } + heldVisibility.map { (bone, shown) ->
                val flag = if (shown) 1f else 0f
                fixedTrack(bone, MontageBoneProperty.VISIBLE, Vec3f(flag, flag, flag))
            }
            val replaced = held.mapTo(HashSet()) { it.bone to it.property }
            result = result.copy(bones = result.bones.filterNot { (it.bone to it.property) in replaced } + held)
        }
        if (heldFields.isNotEmpty()) {
            val entries = componentEntries().associateBy { it.key }
            val updatedOps = result.sceneOps.toMutableList()
            val heldTrackKeys = HashSet<Pair<MontageComponentKey, String>>()
            heldFields.forEach { (key, heldPair) ->
                val (heldSpec, names) = heldPair
                names.forEach { heldTrackKeys += key to it }
                val baseEntry = entries[key] ?: return@forEach
                val merged = ComponentFields.copy(heldSpec, keyedSpec(key, baseEntry.spec), names) ?: return@forEach
                val encoded = SceneComponentData.encode(merged, baseEntry.enabled) ?: return@forEach
                val index = updatedOps.indexOfFirst {
                    val op = it.op as? PrefabOp.SetComponent ?: return@indexOfFirst false
                    op.path == key.path && op.id == key.id
                }
                if (index >= 0) {
                    val existingOp = updatedOps[index]
                    val setOp = existingOp.op as PrefabOp.SetComponent
                    updatedOps[index] = existingOp.copy(op = setOp.copy(component = encoded))
                } else {
                    updatedOps += MontageSceneOp(PrefabOp.SetComponent(key.path, key.id, encoded))
                }
            }
            val filteredTracks = result.tracks.filterNot { track ->
                val id = track.componentId ?: return@filterNot false
                (MontageComponentKey(track.path, id) to track.property) in heldTrackKeys
            }
            result = result.copy(sceneOps = updatedOps, tracks = filteredTracks)
        }
        return result
    }

    private fun fixedTrack(bone: String, property: MontageBoneProperty, value: Vec3f) = MontageBoneTrack(
        bone,
        property,
        listOf(value.x, value.y, value.z).mapIndexed { channel, axis ->
            VfxTrackCurve(
                channel, true, listOf(VfxKey(0f, axis))
            )
        },
    )

    /** Lets go of what is held for [field] of [key], now that it is keyed. */
    private fun releaseField(key: MontageComponentKey, field: String) {
        val (spec, names) = heldFields[key] ?: return
        val rest = names - field
        if (rest.isEmpty()) heldFields.remove(key) else heldFields[key] = spec to rest
    }

    /** Lets go of everything held, as moving the playhead does: the tracks have the say again. */
    private fun letGo() {
        heldEdits.forget()
        heldBones.clear()
        heldVisibility.clear()
        heldFields.clear()
        heldAt = Float.NaN
    }

    /** Starts holding at the playhead, letting go of what was held at another time. */
    private fun beginHold() {
        if (!holding) {
            heldBones.clear()
            heldVisibility.clear()
            heldFields.clear()
        }
        heldAt = timeline.currentTime
    }

    /** Keys [value] for [property] of [bone] at the playhead, in the channels it changes. */
    fun keyBone(bone: String, property: MontageBoneProperty, value: Vec3f) {
        if (!timeline.isRecording) return
        touchBone(bone)
        val track = propertyOf(boneId(bone, property)) ?: return
        val now = keyedValue(bone, property)
        val before = floatArrayOf(now.x, now.y, now.z)
        val after = floatArrayOf(value.x, value.y, value.z)
        val changes = (0..2).filter { abs(after[it] - before[it]) > KEY_EPSILON }.associateWith { after[it] }
        if (changes.isEmpty()) return
        pinned += track.id
        hidden -= track.id
        timeline.recordKeys(track, changes, before)
        commit()
        applyListing()
    }

    /**
     * Puts a key at the playhead on [parts] of what is picked, holding what it shows there, held edits included.
     */
    fun keyPicked(path: List<ScenePathSegment>, picked: MontageComponentKey?, parts: KeyParts = KeyParts.ALL) {
        val entry = picked?.let { componentEntry(it) }
        val keys: List<Pair<AnimProperty<*>, FloatArray?>> = when {
            entry != null -> {
                touchComponent(entry.key)
                val shown = shownSpec(entry.key, entry.spec)
                ComponentFields.animatable(shown)
                    .filter { field -> parts.covers(field.name, keyed = isAnimated(entry.key, field.name)) }
                    .mapNotNull { field ->
                        propertyOf(fieldId(entry.key, field.name))?.let {
                            it to ComponentFields.read(shown, field.name)
                        }
                    }
            }

            path.isNotEmpty() -> {
                val bone = path.last().name
                touchBone(bone)
                PoseParts.filter(parts::covers).mapNotNull { property ->
                    val value = boneValue(bone, property)
                    propertyOf(boneId(bone, property))?.let { it to floatArrayOf(value.x, value.y, value.z) }
                }
            }

            else -> emptyList()
        }
        if (keys.isEmpty()) return
        document.beginGesture()
        keys.forEach { (property, values) ->
            pinned += property.id
            hidden -= property.id
            timeline.addKeyframes(property, timeline.currentTime, values)
            fieldTargets[property.id]?.let { (fieldKey, fieldName) -> releaseField(fieldKey, fieldName) }
        }
        if (entry == null && path.isNotEmpty()) {
            val bone = path.last().name
            if (!hasHeldBone(bone)) heldBones.remove(bone)
        }
        document.endGesture()
        commit()
        applyListing()
    }

    fun isWeightAnimated(clip: String): Boolean = propertyOf(weightId(clip)).isKeyed()

    fun toggleWeight(clip: String) = toggle(weightId(clip))

    private fun toggle(id: String, values: FloatArray? = null) {
        val property = propertyOf(id) ?: return
        if (property.isKeyed()) {
            timeline.clearSelection()
            timeline.edit(TimelineEdits.DELETE_KEYS) { property.curves.forEach { it.keyframes.clear() } }
            pinned -= property.id
        } else {
            pinned += property.id
            hidden -= property.id
            timeline.addKeyframes(property, timeline.currentTime, values)
        }
        commit()
        applyListing()
    }

    private fun applyListing() {
        timeline.groups.forEach(::applyListing)
        timeline.lanes.forEach { lane -> lane.isFiltered = onlySelectedState && laneKey(lane) !in selection }
    }

    private fun applyListing(group: TrackGroup) {
        group.isSelected = pickedGroup != null && groupKeys[group] == pickedGroup
        group.children.forEach(::applyListing)
        val key = groupKeys[group]
        val shown = key == null || !onlySelectedState || key in selection
        val isPicked = pickedGroup != null && key == pickedGroup
        group.properties.forEach { property ->
            property.isListed = shown && property.id !in hidden && (property.isKeyed() || property.id in pinned || isPicked)
        }
        group.isListed = shown && key != null && key in touched
        group.lanes.forEach { it.isListed = group.isListed }
    }

    /** Writes the keys the timeline holds back into the montage, with its length. */
    fun commit() {
        if (suppressCommit) return
        val properties = timeline.allProperties()
        val tracks = properties.mapNotNull { property ->
            val (key, field) = fieldTargets[property.id] ?: return@mapNotNull null
            val current = montage.tracks.firstOrNull {
                it.path == key.path && it.componentId == key.id && it.property == field
            }
            property.stored()?.let {
                current?.copy(curves = it) ?: MontageTrack(
                    path = key.path,
                    componentId = key.id,
                    property = field,
                    curves = it,
                )
            }
        }
        val bones = properties.mapNotNull { property ->
            val (bone, kind) = parseBone(property.id) ?: return@mapNotNull null
            val current = montage.bones.firstOrNull { it.bone == bone && it.property == kind }
            property.stored()?.let { current?.copy(curves = it) ?: MontageBoneTrack(bone, kind, it) }
        }
        val weights = properties.mapNotNull { property ->
            val clip = property.id.takeIf { it.startsWith(WEIGHT) }?.removePrefix(WEIGHT) ?: return@mapNotNull null
            clip to (property.stored()?.firstOrNull()?.keys ?: emptyList())
        }.toMap()
        val clips = montage.clips.map { clip ->
            val keys = weights[clip.id] ?: return@map clip
            clip.copy(weight = keys.map { it.copy(time = it.time - clip.start) })
        }
        val duration = timeline.workAreaEnd
        if (tracks == montage.tracks && bones == montage.bones && clips == montage.clips && duration == montage.duration) return

        suppressCommit = true
        document.edit(recorded = false) { it.copy(tracks = tracks, bones = bones, clips = clips, duration = duration) }
        builtFor = document.revision
        suppressCommit = false
    }

    /** Puts the blocks and markers where the montage has them, keeping the one the author picked picked. */
    private fun refreshSegments() {
        val picked = timeline.selectedSegment?.id
        clipLane.segments.clear()
        montage.clips.forEachIndexed { index, clip ->
            clipLane.segments += TimelineSegment(
                id = clip.id, start = clip.start, length = clip.length, label = clip.animation,
                color = ClipColors[index % ClipColors.size], fadeIn = clip.fadeIn, fadeOut = clip.fadeOut, fades = true,
                row = clip.row,
            )
        }
        playback.refresh()
        val entries = componentEntries().associateBy { it.key }
        windows.forEach { (key, lane) ->
            val sceneOp = ownedSceneOp(key) ?: return@forEach
            val label = entries[key]?.let { componentLabel(it.spec) } ?: key.id.toString().substringBefore('-')
            val color = entries[key]?.let { windowColor(it.spec) } ?: EventColor
            lane.segments.clear()
            sceneOp.windows.forEachIndexed { index, window ->
                val end = window.end ?: montage.duration
                lane.segments += TimelineSegment(
                    id = "$INDEXED$index", start = window.start, length = (end - window.start).coerceAtLeast(0f),
                    label = label, color = color,
                )
            }
        }
        val lanes = listOf(clipLane) + playback.lanes + windows.values
        val again = picked?.let { id ->
            lanes.firstNotNullOfOrNull { lane ->
                lane.segments.firstOrNull { it.id == id }?.let { lane to it }
            }
        }
        timeline.selectSegment(again?.first, again?.second, notify = again == null && picked != null)
    }

    private fun windowLane(key: MontageComponentKey) =
        SegmentLane("window-${key.storageKey()}", montageText("lane_window"), exclusive = true).also { lane ->
            lane.onEdit = { segment ->
                segment.index()?.let { index ->
                    editWindow(key, index) { MontageWindow(segment.start, segment.end.openEnded()) }
                }
            }
            lane.onSelect = { segment -> onPick?.invoke(segment?.let { MontagePick.Component(key) }) }
            lane.menu = { time, segment -> windowMenu(key, time, segment) }
            windows[key] = lane
        }

    private fun clipMoved(segment: TimelineSegment) {
        document.edit(label = UndoLabel(montageKey("edit_clip"))) { montage ->
            montage.copy(clips = montage.clips.map { clip ->
                if (clip.id != segment.id) return@map clip
                val shift = segment.start - clip.start
                val trimmed = abs(segment.end - clip.end) < EPSILON && abs(shift) > EPSILON
                clip.copy(
                    start = segment.start,
                    length = segment.length,
                    from = if (trimmed) (clip.from + shift * clip.speed).coerceAtLeast(0f) else clip.from,
                    fadeIn = segment.fadeIn,
                    fadeOut = segment.fadeOut,
                    row = segment.row,
                    weight = if (trimmed) clip.weight.map { it.copy(time = it.time - shift) } else clip.weight,
                )
            })
        }
        signature = emptyList()
    }

    private fun clipMenu(time: Float, segment: TimelineSegment?): List<UiDropdownItem> {
        if (segment != null) return listOf(
            UiDropdownItem(montageText("duplicate_clip")) {
                document.edit(label = UndoLabel(montageKey("add_clip"))) { montage ->
                    val clip = montage.clips.firstOrNull { it.id == segment.id } ?: return@edit montage
                    val copy = clip.copy(id = freeClipId(montage), start = clip.end)
                    montage.copy(clips = montage.clips + copy.copy(row = freeRow(montage, copy, clip.row)))
                }
            },
            UiDropdownItem(montageText("remove_clip")) {
                document.edit(label = UndoLabel(montageKey("remove_clip"))) { montage ->
                    montage.copy(clips = montage.clips.filterNot { it.id == segment.id })
                }
            },
        )
        val available = clips()
        if (available.isEmpty()) return listOf(UiDropdownItem(montageText("no_clips"), enabled = false) {})
        return listOf(
            UiDropdownItem(montageText("add_clip"), children = available.keys.sorted().map { name ->
                UiDropdownItem(name) { addClip(name, time, available.getValue(name)) }
            }),
        )
    }

    fun addClip(animation: String, time: Float, length: Float) {
        clipLane.isListed = true
        document.edit(label = UndoLabel(montageKey("add_clip"))) { montage ->
            val clip = MontageClip(
                id = freeClipId(montage),
                animation = animation,
                start = time,
                length = length.coerceAtLeast(MIN_DURATION)
            )
            montage.copy(
                clips = montage.clips + clip.copy(row = freeRow(montage, clip)),
                duration = maxOf(montage.duration, clip.end)
            )
        }
    }

    private fun windowMenu(key: MontageComponentKey, time: Float, segment: TimelineSegment?): List<UiDropdownItem> {
        val index = segment?.index()
        val sceneOp = ownedSceneOp(key) ?: return emptyList()
        return listOfNotNull(
            UiDropdownItem(montageText("add_window")) { addWindow(key, time) }.takeIf { index == null },
            UiDropdownItem(montageText("split_window")) {
                editSceneOp(key) { owned ->
                    val window = owned.windows.getOrNull(index ?: return@editSceneOp owned) ?: return@editSceneOp owned
                    val next = owned.windows.toMutableList()
                    next[index] = MontageWindow(window.start, time)
                    next.add(index + 1, MontageWindow(time, window.end))
                    owned.copy(windows = next)
                }
            }.takeIf { index != null },
            UiDropdownItem(montageText("remove_window"), enabled = sceneOp.windows.size > 1) {
                editSceneOp(key) { owned ->
                    owned.copy(windows = owned.windows.filterIndexed { at, _ -> at != index })
                }
            }.takeIf { index != null },
            UiDropdownItem(montageText("remove_attachment"), separatorBefore = true) {
                removeComponent(key)
            },
        )
    }

    /** Hangs the component at [key] once more, from [time] for a short while. */
    fun addWindow(key: MontageComponentKey, time: Float) = editSceneOp(key) { owned ->
        val end = (time + NEW_WINDOW).coerceAtMost(montage.duration)
        owned.copy(windows = (owned.windows + MontageWindow(time, end.openEnded())).sortedBy { it.start })
    }

    fun editWindow(key: MontageComponentKey, index: Int, change: (MontageWindow) -> MontageWindow) =
        editSceneOp(key) { owned ->
            owned.copy(windows = owned.windows.mapIndexed { at, window -> if (at == index) change(window) else window })
        }

    private fun editSceneOp(key: MontageComponentKey, change: (MontageSceneOp) -> MontageSceneOp) {
        document.edit(label = UndoLabel(montageKey("edit_window"))) { montage ->
            montage.copy(sceneOps = montage.sceneOps.map { sceneOp ->
                val op = sceneOp.op as? PrefabOp.SetComponent
                if (op != null && op.path == key.path && op.id == key.id) change(sceneOp) else sceneOp
            })
        }
    }

    fun editClip(id: String, change: (MontageClip) -> MontageClip) {
        document.edit(mergeKey = "clip-$id", label = UndoLabel(montageKey("edit_clip"))) { montage ->
            montage.copy(clips = montage.clips.map { clip ->
                if (clip.id != id) clip else change(clip).let { changed ->
                    changed.copy(row = freeRow(montage, changed, changed.row))
                }
            })
        }
        signature = emptyList()
    }

    /** The end of a stretch, or none when it runs to the end of the montage. */
    private fun Float.openEnded(): Float? = takeIf { it < montage.duration - EPSILON }

    private fun TimelineSegment.index(): Int? = id.removePrefix(INDEXED).toIntOrNull()

    /** The bones that have rows: the ones the montage keys, and the ones the author picked. */
    private fun bonesShown(): List<String> = (montage.bones.map { it.bone } + touched.filter { it.startsWith(BONE) }
        .map { it.removePrefix(BONE) }).distinct()

    /** What the tracks depend on: which components, clips and bones there are and what they offer. */
    private fun signatureOf(entries: List<MontageComponentEntry>): List<Any> = listOf(
        entries.map { entry ->
            listOf(
                entry.key,
                entry.owned,
                ComponentFields.animatable(entry.spec).map { it.name to it.kind },
            )
        },
        montage.clips.map { it.id to it.start },
        montage.bones.map { it.bone }.distinct(),
    )

    private fun buildProperty(propertyId: String, field: ComponentFields.Field): AnimProperty<*> {
        val values = field.values
        return when (field.kind) {
            ComponentFields.Kind.TOGGLE -> AnimProperty(propertyId, field.name, TogglePropertyType, values[0])
            ComponentFields.Kind.NUMBER -> AnimProperty(
                propertyId,
                field.name,
                FloatPropertyType(field.name),
                values[0]
            )

            ComponentFields.Kind.VECTOR -> AnimProperty(
                propertyId,
                field.name,
                if (field.name.contains(ROTATION, ignoreCase = true)) RotationPropertyType(RotationMode.EULER)
                else TranslationPropertyType(),
                Vec3f(values[0], values[1], values[2]),
            )
        }
    }

    private fun fill(property: AnimProperty<*>, curves: List<VfxTrackCurve>?) {
        curves?.forEach { stored ->
            val curve = property.curves.getOrNull(stored.channel) ?: return@forEach
            curve.isVisible = stored.visible
            stored.keys.forEach { key -> curve.keyframes.add(key.toEditor()) }
            curve.sort()
        }
    }

    private fun AnimProperty<*>.stored(): List<VfxTrackCurve>? = curves.mapIndexedNotNull { channel, curve ->
        if (curve.keyframes.isEmpty()) null
        else VfxTrackCurve(channel, curve.isVisible, curve.keyframes.map { key -> key.toStored(curve) })
    }.takeIf { it.isNotEmpty() }

    private fun AnimProperty<*>?.isKeyed(): Boolean = this?.curves?.any { it.keyframes.isNotEmpty() } == true

    private fun propertyOf(id: String): AnimProperty<*>? = timeline.allProperties().firstOrNull { it.id == id }

    private fun fieldId(key: MontageComponentKey, field: String) = "$FIELD${key.storageKey()}|$field"
    private fun boneId(bone: String, property: MontageBoneProperty) = "$BONE$bone|${property.name}"
    private fun weightId(clip: String) = "$WEIGHT$clip"
    private fun componentKey(key: MontageComponentKey) = "$FIELD${key.storageKey()}"
    private fun boneKey(bone: String) = "$BONE$bone"
    private fun laneKey(lane: SegmentLane) = "$LANE${lane.id}"

    private fun parseBone(id: String): Pair<String, MontageBoneProperty>? {
        if (!id.startsWith(BONE)) return null
        val bone = id.removePrefix(BONE).substringBeforeLast('|')
        val property = MontageBoneProperty.entries.firstOrNull { it.name == id.substringAfterLast('|') } ?: return null
        return bone to property
    }

    private fun componentGroupLabel(key: MontageComponentKey, spec: Any) =
        "${key.boneName() ?: montageText("model")} (${componentLabel(spec)})"

    private fun windowColor(spec: Any): Color = when (spec) {
        is VfxComponent -> Color("FF8A3D")
        is Sound -> Color("70BCD8")
        is Decal -> Color("C77DDB")
        is Collider -> Color("E05A5A")
        is IkChain -> Color("4FD1FF")
        is UiPanel -> Color("5FB3E6")
        else -> EventColor
    }

    companion object {
        internal fun isHiddenComponent(value: Any): Boolean =
            ComponentDescriptorRegistry.descriptorOrNull(value::class)?.serializer?.descriptor?.let(ComponentLabels::isHidden) == true

        private const val INDEXED = "at-"
        private const val FIELD = "field|"
        private const val BONE = "bone|"

        /** How alike two turns are, as the cosine of half the angle between them, for them to count as the same. */
        private const val SAME_TURN = 0.99999f
        private const val LANE = "lane|"
        private const val WEIGHT = "weight|"
        private const val ROTATION = "rotation"
        private const val EPSILON = 1e-4f
        private const val KEY_EPSILON = 1e-5f
        private const val MIN_DURATION = 0.1f

        /** How long a stretch added by hand lasts, in seconds, before the author drags it out. */
        private const val NEW_WINDOW = 0.5f

        private val ClipColors =
            listOf(Color("61AFEF"), Color("98C379"), Color("C678DD"), Color("E5C07B"), Color("56B6C2"))
        private val EventColor = Color("E06C75")
    }
}

private fun freeClipId(montage: Montage): String {
    var index = montage.clips.size + 1
    while (montage.clips.any { it.id == "clip$index" }) index++
    return "clip$index"
}

/** The first row from [from] where [clip] covers no other clip, so clips on one row never overlap. */
private fun freeRow(montage: Montage, clip: MontageClip, from: Int = 0): Int {
    var row = from
    while (montage.clips.any { it.id != clip.id && it.row == row && it.start < clip.end && it.end > clip.start }) row++
    return row
}

/** What of a bone is its pose: what the gizmo moves and the bone fields key, its visibility apart. */
internal val PoseParts = listOf(MontageBoneProperty.POSITION, MontageBoneProperty.ROTATION, MontageBoneProperty.SCALE)

internal val PLACEMENT = setOf("offset", "rotation", "scale")

/** Whether these parts take the pose part [property] of a bone. */
private fun KeyParts.covers(property: MontageBoneProperty): Boolean = when (this) {
    KeyParts.LOCATION -> property == MontageBoneProperty.POSITION
    KeyParts.ROTATION -> property == MontageBoneProperty.ROTATION
    KeyParts.SCALE -> property == MontageBoneProperty.SCALE
    KeyParts.ALL -> true
}

/** Whether these parts take the component field [name]; everything means all animatable fields. */
private fun KeyParts.covers(name: String, keyed: Boolean): Boolean = when (this) {
    KeyParts.LOCATION -> name == "offset"
    KeyParts.ROTATION -> name == "rotation"
    KeyParts.SCALE -> name == "scale"
    KeyParts.ALL -> true
}
