package ru.hollowhorizon.hollowengine.client.ui.ide.files.montage

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.ui.ide.componentLabel
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeAnimationDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.PrefabOpEditor
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxDrivenValue
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.*
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.PlaybackLanes
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.PlaybackParts
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.PlaybackPick
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui.TimelineLang
import ru.hollowhorizon.hollowengine.client.ui.inspector.ComponentLabels
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.colliders.Collider
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.models.IkChain
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.models.poseName
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngineOrNull
import ru.hollowhorizon.hollowengine.common.sounds.Sound
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanel
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.eulerDegreesXyz
import ru.hollowhorizon.hollowengine.common.utils.math.eulerRotationXyz
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeSpec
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

internal data class MontageNodeKey(
    val path: List<ScenePathSegment>,
    val name: String,
) {
    fun storageKey(): String = if (path.isEmpty()) name else path.joinToString("/") { "${it.name}#${it.occurrence}" }

    companion object {
        fun ofName(name: String): MontageNodeKey = MontageNodeKey(emptyList(), name)

        fun ofTrack(track: NodeAnimationTrack): MontageNodeKey =
            MontageNodeKey(track.path, track.node.ifBlank { track.path.lastOrNull()?.name.orEmpty() })

        fun parse(storage: String): MontageNodeKey {
            if ('#' !in storage && '/' !in storage) return MontageNodeKey(emptyList(), storage)
            val segments = storage.split('/').mapNotNull { part ->
                val hash = part.lastIndexOf('#')
                if (hash <= 0) return@mapNotNull null
                val segName = part.substring(0, hash)
                val occ = part.substring(hash + 1).toIntOrNull() ?: 1
                ScenePathSegment(segName, occ)
            }
            return if (segments.isEmpty()) MontageNodeKey(emptyList(), storage)
            else MontageNodeKey(segments, segments.last().name)
        }
    }
}

internal data class MontageComponentEntry(
    val key: MontageComponentKey,
    val spec: Any,
    val enabled: Boolean,
    val owned: Boolean,
)

/** What the author picked on the animation's timeline. */
internal sealed interface MontagePick {
    data class Playback(val pick: PlaybackPick) : MontagePick
    data class Component(val key: MontageComponentKey) : MontagePick
    data class Clip(val id: String) : MontagePick
}

internal class MontageTimelineSession(
    private val document: HollowIdeAnimationDocument,
    private val selfIdProvider: () -> String? = { null },
    private val sceneRoot: () -> SceneObject?,
) : TrackListing {
    val timeline = TimelineController(document.history)

    /** Told when the author picks a block or a marker, or lets go of it. */
    var onPick: ((MontagePick?) -> Unit)? = null

    val clipLane = SegmentLane(
        id = "nla-clips",
        name = montageText("lane_clips"),
        arranged = true,
        exclusive = false,
    )

    /** The events and sections of the animation, on lanes of their own. */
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
    private val objectClipLanes = LinkedHashMap<List<ScenePathSegment>, SegmentLane>()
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
    private var activeScopeState by mutableStateOf(TrackListing.ALL_SCOPE)
    private var showAllActive = false

    override val scopes: List<TrackScopeOption> = listOf(
        TrackScopeOption(TrackListing.ALL_SCOPE, TimelineLang.TRACKS_SCOPE_ALL),
        TrackScopeOption(SCOPE_CLIPS, TimelineLang.TRACKS_SCOPE_CLIPS),
        TrackScopeOption(SCOPE_BONES, TimelineLang.TRACKS_SCOPE_BONES),
        TrackScopeOption(SCOPE_COMPONENTS, TimelineLang.TRACKS_SCOPE_COMPONENTS),
    )

    override var activeScope: String
        get() = activeScopeState
        set(value) {
            activeScopeState = value
            applyListing()
        }

    override var onlySelected: Boolean
        get() = onlySelectedState
        set(value) {
            if (value) showAllActive = false
            onlySelectedState = value
            applyListing()
        }

    /*
     * What the author changed in the preview without recording keys: shown over the tracks until the playhead moves
     * or the timeline plays, when the tracks have the say again, as in any animation editor. Keys put it in for good.
     */
    private val heldBones = mutableStateMapOf<MontageNodeKey, BonePoseOffset>()
    private val heldVisibility = mutableStateMapOf<MontageNodeKey, Boolean>()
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
        val bones: Map<MontageNodeKey, BonePoseOffset>,
        val visibility: Map<MontageNodeKey, Boolean>,
        val fields: Map<MontageComponentKey, Pair<Any, Set<String>>>,
    )

    private var suppressCommit = false
    private var builtFor = -1
    private var builtScene: Any? = null
    private var signature: List<Any> = emptyList()

    private val montage: AnimationAsset get() = document.montage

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

        playback.onPick = { pick -> onPick?.invoke(pick?.let(MontagePick::Playback)) }
        clipLane.onSelect = { segment -> onPick?.invoke(segment?.let { MontagePick.Clip(it.id) }) }
        clipLane.onEdit = ::onClipSegmentEdited
        clipLane.menu = { time, segment -> buildClipContextMenu(this, time, segment?.id) }
        timeline.segmentActions = MontageSegmentActions()
        timeline.listing = this
        timeline.lanes += clipLane
        timeline.lanes += playback.lanes
        timeline.advance = playback::advance
    }

    private var clipClipboard: List<AnimationClipPlacement> = emptyList()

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
        objectClipLanes.clear()
        groupKeys.clear()
        fieldTargets.clear()

        entries.forEach { entry ->
            val animatable = ComponentFields.animatable(entry.spec)
            if (!entry.owned && animatable.isEmpty()) return@forEach
            val path = componentGroupPath(entry.key, entry.spec)
            val group = timeline.group(path)
            groupKeys[group] = componentKey(entry.key)
            if (entry.owned) group.lanes += windowLane(entry.key)
            animatable.forEach { field ->
                val propertyId = fieldId(entry.key, field.name)
                fieldTargets[propertyId] = entry.key to field.name
                val property = timeline.addProperty(path, buildProperty(propertyId, field))
                fill(
                    property,
                    montage.properties.firstOrNull {
                        it.path == entry.key.path && it.componentId == entry.key.id && ComponentFields.fieldName(
                            entry.spec, it.property
                        ) == field.name
                    }?.curves,
                )
            }
        }

        bonesShown().forEach { bone -> addBone(bone) }
        addObjectClipLanes()
        addClipWeightsGroup()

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
        val matching = montage.properties.filter { it.path == key.path && it.componentId == key.id }
        return ComponentFields.driveAll(base, matching, timeline.currentTime, 1f)
    }

    fun shownSpec(key: MontageComponentKey, base: Any): Any {
        val keyed = keyedSpec(key, base)
        if (!holding) return keyed
        val (heldSpec, heldNames) = heldFields[key] ?: return keyed
        return ComponentFields.copy(heldSpec, keyed, heldNames) ?: keyed
    }

    fun ownedSceneOp(key: MontageComponentKey): AnimationSceneOp? =
        montage.sceneOps.firstOrNull { (it.op as? PrefabOp.SetComponent)?.let { op -> op.path == key.path && op.id == key.id } == true }

    fun addComponent(path: List<ScenePathSegment>, spec: Any): MontageComponentKey? {
        val data = SceneComponentData.encode(spec, enabled = true) ?: return null
        val id = UUID.randomUUID()
        val key = MontageComponentKey(path, id)
        document.edit(label = UndoLabel("hollowengine.gui.rig_editor.attach")) { montage ->
            val op = AnimationSceneOp(PrefabOp.SetComponent(path, id, data))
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
                properties = montage.properties.filterNot { it.path == key.path && it.componentId == key.id },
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
                montage.sceneOps + AnimationSceneOp(PrefabOp.SetComponent(key.path, key.id, encoded))
            }
            montage.copy(sceneOps = ops)
        }
    }

    fun nodeKeyFor(path: List<ScenePathSegment>, fallbackName: String = ""): MontageNodeKey {
        val name = path.lastOrNull()?.name ?: fallbackName
        if (path.isEmpty()) return MontageNodeKey.ofName(name)
        val insideNestedModel = enclosingNestedActorName(path) != null
        if (!insideNestedModel && montage.nodes.any { it.path.isEmpty() && it.node == name }) {
            return MontageNodeKey.ofName(name)
        }
        return MontageNodeKey(path, name)
    }

    fun nodeKeyFor(node: SceneObject, rootOverride: SceneObject? = currentSceneRoot()): MontageNodeKey {
        val fallbackName = if (node.modelSource != null) node.poseName else node.name
        val root = rootOverride?.takeUnless { it.isRemoved || it.scene.isClosed }
        if (root == null || node === root) return MontageNodeKey.ofName(fallbackName)
        val path = PrefabOpEditor.relativePath(root, node)
        return nodeKeyFor(path, fallbackName)
    }

    private fun addBone(nodeKey: MontageNodeKey) {
        if (propertyOf(boneId(nodeKey, NodeTrackProperty.POSITION)) != null) return
        val groupPath = nodeGroupPath(nodeKey)
        val group = timeline.group(groupPath)
        groupKeys[group] = boneKey(nodeKey)
        NodeTrackProperty.entries.forEach { property ->
            if (property == NodeTrackProperty.WEIGHTS) return@forEach
            val rest = property.rest
            val id = boneId(nodeKey, property)
            val name = montageText("bone_${property.name.lowercase()}")
            val track = timeline.addProperty(
                groupPath,
                when (property) {
                    NodeTrackProperty.ENABLED -> AnimProperty(id, name, TogglePropertyType, rest)
                    NodeTrackProperty.ROTATION -> AnimProperty(
                        id, name, RotationPropertyType(RotationMode.EULER), Vec3f(rest, rest, rest)
                    )

                    else -> AnimProperty(id, name, TranslationPropertyType(), Vec3f(rest, rest, rest))
                },
            )
            fill(
                track,
                montage.nodes.firstOrNull { MontageNodeKey.ofTrack(it) == nodeKey && it.property == property }?.curves,
            )
        }
    }

    /** Whether [nodeKey] is enabled in the animation at the playhead. */
    fun isBoneShown(nodeKey: MontageNodeKey): Boolean {
        if (holding) heldVisibility[nodeKey]?.let { return it }
        val track = propertyOf(boneId(nodeKey, NodeTrackProperty.ENABLED)) ?: return true
        @Suppress("UNCHECKED_CAST") return (track as AnimProperty<Float>).valueAt(timeline.currentTime) >= 0.5f
    }

    /** Keys whether [nodeKey] is enabled at the playhead. */
    fun keyBoneShown(nodeKey: MontageNodeKey, shown: Boolean) {
        if (!timeline.isRecording) return
        touchBone(nodeKey)
        val track = propertyOf(boneId(nodeKey, NodeTrackProperty.ENABLED)) ?: return
        heldVisibility.remove(nodeKey)
        val was = if (isBoneShown(nodeKey)) 1f else 0f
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
        val nodeKey = path.takeIf { it.isNotEmpty() }?.let { nodeKeyFor(it) }
        pickedGroup = selectedComponent?.let(::componentKey) ?: nodeKey?.let(::boneKey)
        selection = components.mapTo(listOfNotNull(nodeKey?.let(::boneKey)).toMutableSet()) { componentKey(it) }
        nodeKey?.let(::touchBone)
        components.forEach(::touchComponent)
        applyListing()
    }

    override fun showAll() {
        val root = sceneRoot()?.takeUnless { it.isRemoved || it.scene.isClosed }
        if (root != null) {
            fun collectBones(node: SceneObject, path: List<ScenePathSegment>) {
                if (node.isRemoved || node.isSynthetic || !node.isPersistent) return
                val childPath =
                    if (node === root) emptyList() else path + ScenePathSegment(node.name, node.importedOccurrence ?: 1)
                if (node !== root) {
                    val key = nodeKeyFor(childPath, if (node.modelSource != null) node.poseName else node.name)
                    if (key.name.isNotBlank()) addBone(key)
                }
                node.physicalChildren.forEach { collectBones(it, childPath) }
            }
            root.physicalChildren.forEach { collectBones(it, emptyList()) }
        }
        showAllActive = true
        activeScopeState = TrackListing.ALL_SCOPE
        hidden.clear()
        timeline.lanes.forEach { it.isListed = true }
        timeline.relistChannels()
        onlySelected = false
    }

    override fun hideUnselected() {
        showAllActive = false
        fun closeUnselected(group: TrackGroup) {
            group.children.forEach(::closeUnselected)
            if (groupKeys[group]?.let { it !in selection } == true) {
                close(group)
            }
        }
        timeline.groups.forEach(::closeUnselected)
        timeline.lanes.filter { laneKey(it) !in selection }.forEach { it.isListed = false }
        applyListing()
    }

    /** Takes the rows of [group] off the list, keys and all, until the author picks it again. */
    private fun close(group: TrackGroup) {
        groupKeys[group]?.let(touched::remove)
        group.properties.forEach { property ->
            pinned -= property.id
            hidden += property.id
        }
    }

    /** Keeps the rows of [key] on the timeline, now that the author picked it. */
    fun touchComponent(key: MontageComponentKey) {
        touch(componentKey(key))
    }

    /** Keeps the rows of [nodeKey] on the timeline, now that the author picked it, building them the first time. */
    fun touchBone(nodeKey: MontageNodeKey) {
        addBone(nodeKey)
        touch(boneKey(nodeKey))
    }

    /** Keeps the group under [key] on the timeline, and brings back the tracks of it the author had closed. */
    private fun touch(key: String) {
        val group = groupKeys.entries.firstOrNull { it.value == key }?.key
        val reopened = group?.properties?.any { hidden.remove(it.id) } == true
        if (touched.add(key) || reopened) applyListing()
    }

    /** Whether [field] of [key] has keys. */
    fun isAnimated(key: MontageComponentKey, field: String): Boolean = propertyOf(fieldId(key, field)).isKeyed()

    /** Reveals and pins [field] of component [key] on the timeline. */
    fun focusField(key: MontageComponentKey, field: String) {
        val id = fieldId(key, field)
        touchComponent(key)
        pinned += id
        hidden -= id
        applyListing()
    }

    /**
     * Returns the timeline-driven [VfxDrivenValue] for [field] of [key], or null when [field] has
     * no visible keyed curves on the timeline.
     */
    fun drivenValue(key: MontageComponentKey, field: String, baseSpec: Any): VfxDrivenValue? {
        val property = propertyOf(fieldId(key, field)) ?: return null
        val channels =
            property.curves.indices.filter { property.curves[it].isVisible && property.curves[it].keyframes.isNotEmpty() }
                .toSet()
        if (channels.isEmpty()) return null
        val shown = shownSpec(key, baseSpec)
        val values = ComponentFields.read(shown, field) ?: return null
        return VfxDrivenValue(values, channels, recording = isRecording) { changes ->
            val next = values.copyOf()
            changes.forEach { (channel, value) ->
                if (channel in next.indices) next[channel] = value
            }
            if (isRecording) {
                keyField(key, field, next, values)
            } else {
                val singleTrack = PropertyAnimationTrack(
                    path = key.path,
                    componentId = key.id,
                    property = field,
                    curves = changes.map { (channel, value) ->
                        TrackCurve(channel, true, listOf(CurveKey(0f, value)))
                    },
                )
                val updated = ComponentFields.drive(shown, field, 0f, singleTrack, 1f) ?: return@VfxDrivenValue
                holdFields(key, updated, listOf(field))
            }
        }
    }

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

    /** Whether [nodeKey] has held pose or visibility edits waiting at the playhead. */
    fun hasHeldBone(nodeKey: MontageNodeKey): Boolean {
        if (!holding) return false
        if (nodeKey in heldVisibility) return true
        val held = heldBones[nodeKey] ?: return false
        return PoseParts.any { property ->
            val heldValue = when (property) {
                NodeTrackProperty.POSITION -> held.position
                NodeTrackProperty.ROTATION -> held.rotation.eulerDegreesXyz()
                NodeTrackProperty.SCALE -> held.scale
                NodeTrackProperty.ENABLED, NodeTrackProperty.WEIGHTS -> Vec3f.ZERO
            }
            val keyed = keyedValue(nodeKey, property)
            abs(heldValue.x - keyed.x) > EPSILON || abs(heldValue.y - keyed.y) > EPSILON || abs(heldValue.z - keyed.z) > EPSILON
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

    fun isBoneAnimated(nodeKey: MontageNodeKey, property: NodeTrackProperty): Boolean =
        propertyOf(boneId(nodeKey, property)).isKeyed()

    /** True when any transform or visibility track on [nodeKey] currently has keyframes in this animation. */
    fun isBoneAnimated(nodeKey: MontageNodeKey): Boolean =
        PoseParts.any { isBoneAnimated(nodeKey, it) } || isBoneAnimated(nodeKey, NodeTrackProperty.ENABLED)

    fun toggleBone(nodeKey: MontageNodeKey, property: NodeTrackProperty) {
        touchBone(nodeKey)
        val values = if (property == NodeTrackProperty.ENABLED) {
            floatArrayOf(if (isBoneShown(nodeKey)) 1f else 0f)
        } else {
            val current = boneValue(nodeKey, property)
            floatArrayOf(current.x, current.y, current.z)
        }
        toggle(boneId(nodeKey, property), values)
        if (property == NodeTrackProperty.ENABLED && isBoneAnimated(nodeKey, property)) {
            heldVisibility.remove(nodeKey)
        } else if (!hasHeldBone(nodeKey)) {
            heldBones.remove(nodeKey)
        }
    }

    /** Where the animation has [property] of [nodeKey] at the playhead: what is held there, what its keys say, or rest. */
    fun boneValue(nodeKey: MontageNodeKey, property: NodeTrackProperty): Vec3f {
        val held = heldBones[nodeKey]?.takeIf { holding }
        if (held != null) when (property) {
            NodeTrackProperty.POSITION -> return held.position
            NodeTrackProperty.ROTATION -> return held.rotation.eulerDegreesXyz()
            NodeTrackProperty.SCALE -> return held.scale
            else -> Unit
        }
        return keyedValue(nodeKey, property)
    }

    /** What the keys of [property] of [nodeKey] say at the playhead, or rest, whatever is held over them. */
    private fun keyedValue(nodeKey: MontageNodeKey, property: NodeTrackProperty): Vec3f {
        val rest = Vec3f(property.rest, property.rest, property.rest)
        val track = propertyOf(boneId(nodeKey, property)) ?: return rest
        @Suppress("UNCHECKED_CAST") return (track as AnimProperty<Vec3f>).valueAt(timeline.currentTime)
    }

    fun bonePose(nodeKey: MontageNodeKey): BonePoseOffset = BonePoseOffset(
        boneValue(nodeKey, NodeTrackProperty.POSITION),
        eulerRotationXyz(boneValue(nodeKey, NodeTrackProperty.ROTATION)),
        boneValue(nodeKey, NodeTrackProperty.SCALE),
    )

    /** An edit of [property] of [nodeKey]: keyed while the timeline records, held until the playhead moves otherwise. */
    fun editBone(nodeKey: MontageNodeKey, property: NodeTrackProperty, value: Vec3f) {
        val pose = bonePose(nodeKey)
        val edited = when (property) {
            NodeTrackProperty.POSITION -> pose.copy(position = value)
            NodeTrackProperty.ROTATION -> pose.copy(rotation = eulerRotationXyz(value))
            NodeTrackProperty.SCALE -> pose.copy(scale = value)
            else -> pose
        }
        if (timeline.isRecording) keyPose(nodeKey, edited) else holdBone(nodeKey, edited)
    }

    /**
     * Keys [pose] of [nodeKey] at the playhead in the parts it differs from the keys there, what was held of it
     * included, and lets go of the hold, so the keys show.
     */
    fun keyPose(nodeKey: MontageNodeKey, pose: BonePoseOffset) {
        keyBone(nodeKey, NodeTrackProperty.POSITION, pose.position)
        val turned = eulerRotationXyz(keyedValue(nodeKey, NodeTrackProperty.ROTATION))
        if (abs(turned.dot(pose.rotation)) < SAME_TURN) {
            keyBone(nodeKey, NodeTrackProperty.ROTATION, pose.rotation.eulerDegreesXyz())
        }
        keyBone(nodeKey, NodeTrackProperty.SCALE, pose.scale)
        heldBones.remove(nodeKey)
    }

    /** Shows or hides [nodeKey]: keyed while the timeline records, held until the playhead moves otherwise. */
    fun editBoneShown(nodeKey: MontageNodeKey, shown: Boolean) {
        if (timeline.isRecording) return keyBoneShown(nodeKey, shown)
        touchBone(nodeKey)
        beginHold()
        heldEdits.record { heldVisibility[nodeKey] = shown }
    }

    /** Holds [pose] of [nodeKey] at the playhead while keys are not recorded. */
    fun holdBone(nodeKey: MontageNodeKey, pose: BonePoseOffset) {
        touchBone(nodeKey)
        beginHold()
        heldEdits.record { heldBones[nodeKey] = pose }
    }

    /** Holds [names] of [spec] at [key] at the playhead over what the tracks write. */
    fun holdFields(key: MontageComponentKey, spec: Any, names: Collection<String>) {
        touchComponent(key)
        beginHold()
        heldEdits.record { heldFields[key] = spec to (heldFields[key]?.second.orEmpty() + names) }
    }

    /** [montage] with any held bones and component fields at the playhead applied for preview playback. */
    fun withHeldMontage(montage: AnimationAsset): AnimationAsset {
        if (!holding) return montage
        var result = montage
        if (heldBones.isNotEmpty() || heldVisibility.isNotEmpty()) {
            val held = heldBones.flatMap { (nodeKey, pose) ->
                listOf(
                    fixedTrack(nodeKey, NodeTrackProperty.POSITION, pose.position),
                    fixedTrack(nodeKey, NodeTrackProperty.ROTATION, pose.rotation.eulerDegreesXyz()),
                    fixedTrack(nodeKey, NodeTrackProperty.SCALE, pose.scale),
                )
            } + heldVisibility.map { (nodeKey, shown) ->
                val flag = if (shown) 1f else 0f
                fixedTrack(nodeKey, NodeTrackProperty.ENABLED, Vec3f(flag, flag, flag))
            }
            val replaced = held.mapTo(HashSet()) { MontageNodeKey.ofTrack(it) to it.property }
            result =
                result.copy(nodes = result.nodes.filterNot { (MontageNodeKey.ofTrack(it) to it.property) in replaced } + held)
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
                    updatedOps += AnimationSceneOp(PrefabOp.SetComponent(key.path, key.id, encoded))
                }
            }
            val filteredTracks = result.properties.filterNot { track ->
                val id = track.componentId ?: return@filterNot false
                (MontageComponentKey(track.path, id) to track.property) in heldTrackKeys
            }
            result = result.copy(sceneOps = updatedOps, properties = filteredTracks)
        }
        return result
    }

    private fun fixedTrack(nodeKey: MontageNodeKey, property: NodeTrackProperty, value: Vec3f) = NodeAnimationTrack(
        node = nodeKey.name,
        property = property,
        curves = listOf(value.x, value.y, value.z).mapIndexed { channel, axis ->
            TrackCurve(
                channel, true, listOf(CurveKey(0f, axis))
            )
        },
        path = nodeKey.path,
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

    /** Keys [value] for [property] of [nodeKey] at the playhead, in the channels it changes. */
    fun keyBone(nodeKey: MontageNodeKey, property: NodeTrackProperty, value: Vec3f) {
        if (!timeline.isRecording) return
        touchBone(nodeKey)
        val track = propertyOf(boneId(nodeKey, property)) ?: return
        val now = keyedValue(nodeKey, property)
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
        val nodeKey = if (entry == null && path.isNotEmpty()) nodeKeyFor(path) else null
        val keys: List<Pair<AnimProperty<*>, FloatArray?>> = when {
            entry != null -> {
                touchComponent(entry.key)
                val shown = shownSpec(entry.key, entry.spec)
                ComponentFields.animatable(shown).filter { field -> parts.covers(field.name) }.mapNotNull { field ->
                        propertyOf(fieldId(entry.key, field.name))?.let {
                            it to ComponentFields.read(shown, field.name)
                        }
                    }
            }

            nodeKey != null -> {
                touchBone(nodeKey)
                PoseParts.filter(parts::covers).mapNotNull { property ->
                    val value = boneValue(nodeKey, property)
                    propertyOf(boneId(nodeKey, property))?.let { it to floatArrayOf(value.x, value.y, value.z) }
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
        if (nodeKey != null && !hasHeldBone(nodeKey)) {
            heldBones.remove(nodeKey)
        }
        document.endGesture()
        commit()
        applyListing()
    }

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
        val clipsVisibleByScope = activeScopeState == TrackListing.ALL_SCOPE || activeScopeState == SCOPE_CLIPS
        timeline.groups.forEach(::applyListing)
        clipLane.isFiltered = !clipsVisibleByScope || (onlySelectedState && laneKey(clipLane) !in selection)
        playback.lanes.forEach { lane ->
            lane.isFiltered = !clipsVisibleByScope || (onlySelectedState && laneKey(lane) !in selection)
        }
    }

    private fun applyListing(group: TrackGroup) {
        group.isSelected = pickedGroup != null && groupKeys[group] == pickedGroup
        group.children.forEach(::applyListing)
        val key = groupKeys[group]
        val hasObjectClipLane = group.lanes.any { it in objectClipLanes.values }
        val propertiesMatchScope = when (activeScopeState) {
            SCOPE_CLIPS -> key == CLIP_WEIGHTS_GROUP_KEY
            SCOPE_BONES -> key != null && key.startsWith(BONE)
            SCOPE_COMPONENTS -> key != null && key.startsWith(FIELD)
            else -> true
        }
        val selectionAllows = key == null || key == CLIP_WEIGHTS_GROUP_KEY || !onlySelectedState || key in selection
        val isPicked = pickedGroup != null && key == pickedGroup
        val isTouched = key != null && (key in touched || key == CLIP_WEIGHTS_GROUP_KEY)
        group.properties.forEach { property ->
            property.isListed =
                propertiesMatchScope && selectionAllows && property.id !in hidden && (showAllActive || property.isKeyed() || property.id in pinned || isPicked || (!onlySelectedState && isTouched))
        }
        group.isListed = false
        group.lanes.forEach { lane ->
            val isObjClips = lane in objectClipLanes.values
            lane.isListed = if (isObjClips) {
                val scopeAllowsClips = activeScopeState == TrackListing.ALL_SCOPE || activeScopeState == SCOPE_CLIPS
                scopeAllowsClips && selectionAllows && (showAllActive || hasObjectClipLane)
            } else {
                val scopeAllowsWindows =
                    activeScopeState == TrackListing.ALL_SCOPE || activeScopeState == SCOPE_COMPONENTS
                scopeAllowsWindows && selectionAllows && (showAllActive || (key != null && key in touched))
            }
        }
    }

    /** Writes the keys the timeline holds back into the animation, with its length. */
    fun commit() {
        if (suppressCommit) return
        val properties = timeline.allProperties()
        val tracks = properties.mapNotNull { property ->
            val (key, field) = fieldTargets[property.id] ?: return@mapNotNull null
            val current = montage.properties.firstOrNull {
                it.path == key.path && it.componentId == key.id && it.property == field
            }
            property.stored()?.let {
                current?.copy(curves = it) ?: PropertyAnimationTrack(
                    path = key.path,
                    componentId = key.id,
                    property = field,
                    curves = it,
                )
            }
        }
        val bones = properties.mapNotNull { property ->
            val (nodeKey, kind) = parseBone(property.id) ?: return@mapNotNull null
            val current = montage.nodes.firstOrNull { MontageNodeKey.ofTrack(it) == nodeKey && it.property == kind }
            property.stored()?.let {
                current?.copy(curves = it) ?: NodeAnimationTrack(
                    node = nodeKey.name,
                    property = kind,
                    curves = it,
                    path = nodeKey.path,
                )
            }
        }
        val preservedWeights = montage.nodes.filter { it.property == NodeTrackProperty.WEIGHTS }
        val nextNodes = bones + preservedWeights
        val nextClips = montage.clips.map { placement ->
            if (placement.weightCurve.isEmpty()) placement
            else {
                val prop = propertyOf(clipWeightId(placement.id))
                val updatedCurve = prop?.curves?.firstOrNull()?.keyframes?.map { key ->
                    key.toStored(prop.curves.first()).let { stored ->
                        stored.copy(time = (stored.time - placement.start).coerceIn(0f, placement.length))
                    }
                }?.sortedBy { it.time }
                if (!updatedCurve.isNullOrEmpty()) placement.copy(weightCurve = updatedCurve) else placement
            }
        }
        val duration = timeline.workAreaEnd
        if (tracks == montage.properties && nextNodes == montage.nodes && nextClips == montage.clips && duration == montage.duration) return

        suppressCommit = true
        document.edit(recorded = false) {
            it.copy(clips = nextClips, properties = tracks, nodes = nextNodes, duration = duration)
        }
        builtFor = document.revision
        suppressCommit = false
    }

    /** Puts the blocks and markers where the animation has them, keeping the ones the author picked picked. */
    private fun refreshSegments() {
        val pickedIds = timeline.selectedSegments.map { it.segment.id }
        playback.refresh()
        refreshClipSegments()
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
        val lanes = listOf(clipLane) + objectClipLanes.values + playback.lanes + windows.values
        val again = pickedIds.mapNotNull { id ->
            lanes.firstNotNullOfOrNull { lane ->
                lane.segments.firstOrNull { it.id == id }?.let { TimelineController.SegmentPick(lane, it) }
            }
        }
        timeline.selectSegments(again, additive = false, notify = again.isEmpty() && pickedIds.isNotEmpty())
    }

    internal fun currentSceneRoot(): SceneObject? = sceneRoot()?.takeUnless { it.isRemoved || it.scene.isClosed }

    internal fun previewTargetId(): String = montage.previewTarget

    internal fun selfAnimationId(): String? = selfIdProvider()

    internal fun clipById(id: String): AnimationClipPlacement? = montage.clips.firstOrNull { it.id == id }

    internal fun clipLaneFor(path: List<ScenePathSegment>): SegmentLane =
        if (path.isEmpty()) clipLane else objectClipLanes[path] ?: clipLane

    internal fun addClip(
        clipRef: String,
        time: Float,
        targetPath: List<ScenePathSegment> = emptyList(),
    ): AnimationClipPlacement {
        val start = time.coerceAtLeast(0f)
        val scopeRoot = targetPath.takeIf { it.isNotEmpty() }
            ?.let { currentSceneRoot()?.resolveRelative(it) } ?: currentSceneRoot()
        val sourceLen = MontageClipCatalog.sourceDurationOf(clipRef, scopeRoot, montage.previewTarget) ?: 1f
        val length = sourceLen.coerceAtLeast(MIN_DURATION)
        val sameTargetClips = montage.clips.filter { it.path == targetPath }
        val freeRow = run {
            var r = 0
            while (sameTargetClips.any { it.row == r && it.start < start + length - EPSILON && it.end > start + EPSILON }) {
                r++
            }
            r
        }
        val created = AnimationClipPlacement(
            clip = clipRef,
            path = targetPath,
            row = freeRow,
            start = start,
            length = length,
        )
        document.edit(label = UndoLabel(montageKey("add_clip"))) { current ->
            val expandedDuration = maxOf(current.duration, created.end)
            current.copy(clips = current.clips + created, duration = expandedDuration)
        }
        if (targetPath.isEmpty()) clipLane.isListed = true else touchBone(nodeKeyFor(targetPath))
        sync(builtScene)
        val targetLane = clipLaneFor(targetPath)
        targetLane.segments.firstOrNull { it.id == created.id }?.let { seg ->
            timeline.selectSegment(targetLane, seg)
        }
        onPick?.invoke(MontagePick.Clip(created.id))
        return created
    }

    internal fun editClip(
        id: String,
        mergeKey: String? = null,
        change: (AnimationClipPlacement) -> AnimationClipPlacement,
    ) {
        document.edit(mergeKey = mergeKey, label = UndoLabel(montageKey("edit_clip"))) { current ->
            current.copy(clips = current.clips.map { if (it.id == id) change(it) else it })
        }
    }

    internal fun splitClip(id: String, time: Float) {
        val target = clipById(id) ?: return
        if (time <= target.start + 0.05f || time >= target.end - 0.05f) return
        val leftLen = time - target.start
        val rightLen = target.end - time
        val left = target.copy(
            length = leftLen,
            fadeIn = target.fadeIn.coerceAtMost(leftLen),
            fadeOut = 0f,
            weightCurve = emptyList(),
        )
        val right = target.copy(
            id = UUID.randomUUID().toString(),
            start = time,
            length = rightLen,
            trimIn = (target.trimIn + leftLen * target.safeSpeed).coerceAtLeast(0f),
            fadeIn = 0f,
            fadeOut = target.fadeOut.coerceAtMost(rightLen),
            weightCurve = emptyList(),
        )
        document.edit(label = UndoLabel(montageKey("split_window"))) { current ->
            val idx = current.clips.indexOfFirst { it.id == id }
            if (idx < 0) current else {
                val next = current.clips.toMutableList()
                next[idx] = left
                next.add(idx + 1, right)
                current.copy(clips = next)
            }
        }
    }

    internal fun duplicateClip(id: String) {
        val target = clipById(id) ?: return
        val copyStart = target.end
        val siblings = montage.clips.filter { it.path == target.path }
        val freeRow =
            if (siblings.none { it.row == target.row && it.start < copyStart + target.length - EPSILON && it.end > copyStart + EPSILON }) {
                target.row
            } else {
                (siblings.maxOfOrNull { it.row } ?: 0) + 1
            }
        val copy = target.copy(
            id = UUID.randomUUID().toString(),
            start = copyStart,
            row = freeRow,
        )
        document.edit(label = UndoLabel(montageKey("duplicate_clip"))) { current ->
            current.copy(
                clips = current.clips + copy,
                duration = maxOf(current.duration, copy.end),
            )
        }
        sync(builtScene)
        val targetLane = clipLaneFor(copy.path)
        targetLane.segments.firstOrNull { it.id == copy.id }?.let { seg ->
            timeline.selectSegment(targetLane, seg)
        }
        onPick?.invoke(MontagePick.Clip(copy.id))
    }

    internal fun removeClip(id: String) {
        removeClips(setOf(id))
    }

    internal fun removeClips(ids: Set<String>) {
        if (ids.isEmpty()) return
        document.edit(label = UndoLabel(montageKey("remove_clip"))) { current ->
            current.copy(clips = current.clips.filterNot { it.id in ids })
        }
        if (timeline.selectedSegments.any { it.segment.id in ids }) {
            val remaining = timeline.selectedSegments.filterNot { it.segment.id in ids }
            timeline.selectSegments(remaining, additive = false)
            if (remaining.isEmpty()) onPick?.invoke(null)
        }
    }

    internal fun duplicateClips(ids: List<String>): List<AnimationClipPlacement> {
        val targets = ids.mapNotNull(::clipById)
        if (targets.isEmpty()) return emptyList()
        val minStart = targets.minOf { it.start }
        val maxEnd = targets.maxOf { it.end }
        val shift = (maxEnd - minStart).coerceAtLeast(0.05f)
        val copies = targets.map { target ->
            target.copy(
                id = UUID.randomUUID().toString(),
                start = target.start + shift,
            )
        }
        document.edit(label = UndoLabel(montageKey("duplicate_clip"))) { current ->
            val maxCopyEnd = copies.maxOf { it.end }
            current.copy(
                clips = current.clips + copies,
                duration = maxOf(current.duration, maxCopyEnd),
            )
        }
        sync(builtScene)
        selectClipsById(copies.map { it.id })
        return copies
    }

    internal fun pasteClips(atTime: Float): List<AnimationClipPlacement> {
        if (clipClipboard.isEmpty()) return emptyList()
        val anchor = atTime.coerceAtLeast(0f)
        val minStart = clipClipboard.minOf { it.start }
        val pasted = clipClipboard.map { clip ->
            clip.copy(
                id = UUID.randomUUID().toString(),
                start = (anchor + (clip.start - minStart)).coerceAtLeast(0f),
            )
        }
        document.edit(label = UndoLabel(montageKey("add_clip"))) { current ->
            val maxCopyEnd = pasted.maxOf { it.end }
            current.copy(
                clips = current.clips + pasted,
                duration = maxOf(current.duration, maxCopyEnd),
            )
        }
        pasted.forEach { clip ->
            if (clip.path.isEmpty()) clipLane.isListed = true else touchBone(nodeKeyFor(clip.path))
        }
        sync(builtScene)
        selectClipsById(pasted.map { it.id })
        return pasted
    }

    private fun selectClipsById(ids: List<String>) {
        val picks = ids.mapNotNull { id ->
            val clip = clipById(id) ?: return@mapNotNull null
            val lane = clipLaneFor(clip.path)
            lane.segments.firstOrNull { it.id == id }?.let { TimelineController.SegmentPick(lane, it) }
        }
        if (picks.isNotEmpty()) {
            timeline.selectSegments(picks, additive = false)
            onPick?.invoke(MontagePick.Clip(picks.last().segment.id))
        }
    }

    private fun isClipLane(lane: SegmentLane): Boolean = lane === clipLane || lane in objectClipLanes.values

    private fun applySegmentToPlacement(
        current: AnimationClipPlacement,
        segment: TimelineSegment,
    ): AnimationClipPlacement = current.copy(
        start = segment.start.coerceAtLeast(0f),
        length = segment.length.coerceAtLeast(0.05f),
        fadeIn = segment.fadeIn.coerceAtLeast(0f),
        fadeOut = segment.fadeOut.coerceAtLeast(0f),
        trimIn = segment.trimIn.coerceAtLeast(0f),
        speed = segment.speed.coerceIn(AnimationClipPlacement.MIN_SPEED, AnimationClipPlacement.MAX_SPEED),
        row = segment.row.coerceAtLeast(0),
    )

    private inner class MontageSegmentActions : SegmentActions {
        override val hasClipboard: Boolean get() = clipClipboard.isNotEmpty()

        override fun clearClipboard() {
            clipClipboard = emptyList()
        }

        override fun copy(picks: List<TimelineController.SegmentPick>): Boolean {
            val clips = picks.filter { isClipLane(it.lane) }.mapNotNull { clipById(it.segment.id) }
            if (clips.isEmpty()) return false
            clipClipboard = clips
            return true
        }

        override fun cut(picks: List<TimelineController.SegmentPick>): Boolean {
            if (!copy(picks)) return false
            val ids = picks.filter { isClipLane(it.lane) }.mapTo(LinkedHashSet()) { it.segment.id }
            removeClips(ids)
            return true
        }

        override fun paste(atTime: Float): Boolean = pasteClips(atTime).isNotEmpty()

        override fun duplicate(picks: List<TimelineController.SegmentPick>): Boolean {
            val ids = picks.filter { isClipLane(it.lane) }.map { it.segment.id }
            return duplicateClips(ids).isNotEmpty()
        }

        override fun delete(picks: List<TimelineController.SegmentPick>): Boolean {
            val clipIds = picks.filter { isClipLane(it.lane) }.mapTo(LinkedHashSet()) { it.segment.id }
            if (clipIds.isEmpty()) return false
            removeClips(clipIds)
            return true
        }

        override fun commitBatch(picks: List<TimelineController.SegmentPick>): Boolean {
            val clipEdits = picks.filter { isClipLane(it.lane) }.associate { it.segment.id to it.segment }
            val otherEdits = picks.filterNot { isClipLane(it.lane) }
            if (clipEdits.isNotEmpty()) {
                document.edit(label = UndoLabel(montageKey("edit_clip"))) { current ->
                    val updated = current.clips.map { clip ->
                        val seg = clipEdits[clip.id]
                        if (seg != null) applySegmentToPlacement(clip, seg) else clip
                    }
                    val maxEnd = updated.maxOfOrNull { it.end } ?: 0f
                    current.copy(clips = updated, duration = maxOf(current.duration, maxEnd))
                }
            }
            if (otherEdits.isNotEmpty()) {
                document.beginGesture()
                otherEdits.forEach { it.lane.onEdit?.invoke(it.segment) }
                document.endGesture()
            }
            return true
        }
    }

    internal fun toggleClipWeightCurve(id: String, enable: Boolean) {
        document.edit(label = UndoLabel(montageKey("weight"))) { current ->
            current.copy(
                clips = current.clips.map { clip ->
                    if (clip.id != id) clip
                    else clip.copy(weightCurve = if (enable) initialWeightCurveKeys(clip) else emptyList())
                },
            )
        }
    }

    private fun onClipSegmentEdited(segment: TimelineSegment) {
        editClip(segment.id) { current -> applySegmentToPlacement(current, segment) }
    }

    private fun addObjectClipLanes() {
        val discovered = MontageClipCatalog.collectAnimatableActorPaths(currentSceneRoot())
        val paths = (discovered + montage.clips.map { it.path }.filter { it.isNotEmpty() }).distinct()
        for (path in paths) {
            val actorKey = nodeKeyFor(path)
            addBone(actorKey)
            val nodeKey = boneKey(actorKey)
            val existingGroup = groupKeys.entries.firstOrNull { it.value == nodeKey }?.key
            val label = if (path.size == 1) path.last().name else MontageClipCatalog.pathDisplayLabel(path)
            val group = existingGroup ?: timeline.group(listOf(label)).also {
                groupKeys[it] = nodeKey
            }
            val pathId = path.joinToString("/") { "${it.name}#${it.occurrence}" }
            val lane = SegmentLane(
                id = "nla-clips-$pathId",
                name = montageText("lane_clips"),
                arranged = true,
                exclusive = false,
            ).apply {
                onSelect = { segment -> onPick?.invoke(segment?.let { MontagePick.Clip(it.id) }) }
                onEdit = ::onClipSegmentEdited
                menu = { time, segment -> buildClipContextMenu(this@MontageTimelineSession, time, segment?.id, path) }
            }
            objectClipLanes[path] = lane
            group.lanes.add(0, lane)
        }
    }

    private fun refreshClipSegments() {
        val root = currentSceneRoot()
        val previewTarget = montage.previewTarget
        clipLane.segments.clear()
        objectClipLanes.values.forEach { it.segments.clear() }
        for (placement in montage.clips) {
            val scopeRoot = placement.path.takeIf { it.isNotEmpty() }?.let { root?.resolveRelative(it) } ?: root
            val sourceDuration = MontageClipCatalog.sourceDurationOf(placement.clip, scopeRoot, previewTarget)
            val targetLane = if (placement.path.isEmpty()) clipLane else objectClipLanes[placement.path] ?: clipLane
            targetLane.segments += TimelineSegment(
                id = placement.id,
                start = placement.start,
                length = placement.length.coerceAtLeast(0.05f),
                label = MontageClipCatalog.clipLabel(placement.clip),
                color = MontageClipCatalog.clipColor(placement),
                fadeIn = placement.fadeIn,
                fadeOut = placement.fadeOut,
                fades = true,
                row = placement.row.coerceAtLeast(0),
                trimIn = placement.trimIn,
                speed = placement.speed,
                sourceDuration = sourceDuration,
                playMode = placement.playMode,
                supportsTimeStretch = true,
                badge = MontageClipCatalog.clipBadge(placement),
                onOpenSource = {
                    if (placement.clip.isNotBlank()) {
                        MontageClipCatalog.openInIde(placement.clip, montage.previewTarget, scopeRoot)
                    }
                },
            )
        }
    }

    private fun addClipWeightsGroup() {
        val weighted = montage.clips.filter { it.weightCurve.isNotEmpty() }
        if (weighted.isEmpty()) return
        val path = listOf(montageText("group_weights"))
        val group = timeline.group(path)
        groupKeys[group] = CLIP_WEIGHTS_GROUP_KEY
        for (placement in weighted) {
            val propId = clipWeightId(placement.id)
            val label = MontageClipCatalog.clipLabel(placement.clip)
            val prop = timeline.addProperty(
                path,
                AnimProperty(
                    id = propId,
                    name = label,
                    type = FloatPropertyType(montageText("weight"), ChannelBounds(0f, 1f)),
                    defaultValue = placement.weight,
                ),
            )
            val shifted = placement.weightCurve.map { key -> key.copy(time = placement.start + key.time) }
            fill(prop, listOf(TrackCurve(0, true, shifted)))
        }
    }

    private fun windowLane(key: MontageComponentKey) =
        SegmentLane("window-${key.storageKey()}", montageText("lane_window"), exclusive = true).also { lane ->
            lane.onEdit = { segment ->
                segment.index()?.let { index ->
                    editWindow(key, index) { AnimationWindow(segment.start, segment.end.openEnded()) }
                }
            }
            lane.onSelect = { segment -> onPick?.invoke(segment?.let { MontagePick.Component(key) }) }
            lane.menu = { time, segment -> windowMenu(key, time, segment) }
            windows[key] = lane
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
                    next[index] = AnimationWindow(window.start, time)
                    next.add(index + 1, AnimationWindow(time, window.end))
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
        owned.copy(windows = (owned.windows + AnimationWindow(time, end.openEnded())).sortedBy { it.start })
    }

    fun editWindow(key: MontageComponentKey, index: Int, change: (AnimationWindow) -> AnimationWindow) =
        editSceneOp(key) { owned ->
            owned.copy(windows = owned.windows.mapIndexed { at, window -> if (at == index) change(window) else window })
        }

    private fun editSceneOp(key: MontageComponentKey, change: (AnimationSceneOp) -> AnimationSceneOp) {
        document.edit(label = UndoLabel(montageKey("edit_window"))) { montage ->
            montage.copy(sceneOps = montage.sceneOps.map { sceneOp ->
                val op = sceneOp.op as? PrefabOp.SetComponent
                if (op != null && op.path == key.path && op.id == key.id) change(sceneOp) else sceneOp
            })
        }
    }

    /** The end of a stretch, or none when it runs to the end of the animation. */
    private fun Float.openEnded(): Float? = takeIf { it < montage.duration - EPSILON }

    private fun TimelineSegment.index(): Int? = id.removePrefix(INDEXED).toIntOrNull()

    /** The nodes/bones that have rows: the ones the animation keys, and the ones the author picked. */
    private fun bonesShown(): List<MontageNodeKey> =
        (montage.nodes.map(MontageNodeKey::ofTrack) + touched.filter { it.startsWith(BONE) }
            .map { MontageNodeKey.parse(it.removePrefix(BONE)) }).distinct()

    /** What the tracks depend on: which components, bones, and clip target paths there are and what they offer. */
    private fun signatureOf(entries: List<MontageComponentEntry>): List<Any> = listOf(
        entries.map { entry ->
            listOf(
                entry.key,
                entry.owned,
                ComponentFields.animatable(entry.spec).map { it.name to it.kind },
            )
        },
        montage.nodes.map(MontageNodeKey::ofTrack).distinct(),
        MontageClipCatalog.collectAnimatableActorPaths(currentSceneRoot()),
        montage.clips.map { it.path }.distinct(),
        montage.clips.filter { it.weightCurve.isNotEmpty() }.map { listOf(it.id, it.clip, it.start) },
    )

    private fun buildProperty(propertyId: String, field: ComponentFields.Field): AnimProperty<*> {
        val values = field.values
        return when (field.kind) {
            ComponentFields.Kind.TOGGLE -> AnimProperty(propertyId, field.name, TogglePropertyType, values[0])
            ComponentFields.Kind.NUMBER -> AnimProperty(
                propertyId, field.name, FloatPropertyType(field.name), values[0]
            )

            ComponentFields.Kind.VECTOR -> AnimProperty(
                propertyId,
                field.name,
                if (field.name.contains(ROTATION, ignoreCase = true)) RotationPropertyType(RotationMode.EULER)
                else TranslationPropertyType(),
                Vec3f(values[0], values[1], values[2]),
            )

            ComponentFields.Kind.COLOR -> AnimProperty(
                propertyId,
                field.name,
                ColorChannelsPropertyType,
                values.copyOf(4),
            )
        }
    }

    private fun fill(property: AnimProperty<*>, curves: List<TrackCurve>?) {
        curves?.forEach { stored ->
            val curve = property.curves.getOrNull(stored.channel) ?: return@forEach
            curve.isVisible = stored.visible
            stored.keys.forEach { key -> curve.keyframes.add(key.toEditor()) }
            curve.sort()
        }
    }

    private fun AnimProperty<*>.stored(): List<TrackCurve>? = curves.mapIndexedNotNull { channel, curve ->
        if (curve.keyframes.isEmpty()) null
        else TrackCurve(channel, curve.isVisible, curve.keyframes.map { key -> key.toStored(curve) })
    }.takeIf { it.isNotEmpty() }

    private fun AnimProperty<*>?.isKeyed(): Boolean = this?.curves?.any { it.keyframes.isNotEmpty() } == true

    private fun propertyOf(id: String): AnimProperty<*>? = timeline.allProperties().firstOrNull { it.id == id }

    private fun fieldId(key: MontageComponentKey, field: String) = "$FIELD${key.storageKey()}|$field"
    private fun boneId(nodeKey: MontageNodeKey, property: NodeTrackProperty) =
        "$BONE${nodeKey.storageKey()}|${property.name}"

    private fun clipWeightId(clipId: String) = "$CLIP_WEIGHT$clipId"
    private fun componentKey(key: MontageComponentKey) = "$FIELD${key.storageKey()}"
    private fun boneKey(nodeKey: MontageNodeKey) = "$BONE${nodeKey.storageKey()}"
    private fun laneKey(lane: SegmentLane) = "$LANE${lane.id}"

    private fun parseBone(id: String): Pair<MontageNodeKey, NodeTrackProperty>? {
        if (!id.startsWith(BONE)) return null
        val storage = id.removePrefix(BONE).substringBeforeLast('|')
        val property = NodeTrackProperty.entries.firstOrNull { it.name == id.substringAfterLast('|') } ?: return null
        return MontageNodeKey.parse(storage) to property
    }

    /** Returns the enclosing nested actor/model name when [path] addresses a bone strictly inside a child model. */
    private fun enclosingNestedActorName(path: List<ScenePathSegment>): String? {
        if (path.size <= 1) return null
        val root = currentSceneRoot() ?: return null
        val engine = root.scene.poseEngineOrNull
        for (len in path.size - 1 downTo 1) {
            val prefix = path.subList(0, len)
            val node = root.resolveRelative(prefix) ?: continue
            if (node.modelSource == null && (node.hasMountedModel || engine?.modelOf(node) != null || node.sceneSource != null)) {
                return if (prefix.size == 1) node.name else MontageClipCatalog.pathDisplayLabel(prefix)
            }
        }
        return null
    }

    private fun nodeGroupPath(nodeKey: MontageNodeKey): List<String> {
        val parentActor = enclosingNestedActorName(nodeKey.path)
        if (parentActor != null) {
            val leaf = if (isSceneActorNode(nodeKey)) nodeKey.name else "${montageText("bone")} (${nodeKey.name})"
            return listOf(parentActor, leaf)
        }
        if (isSceneActorNode(nodeKey)) {
            val label = if (nodeKey.path.size > 1) MontageClipCatalog.pathDisplayLabel(nodeKey.path) else nodeKey.name
            return listOf(label)
        }
        return listOf("${montageText("bone")} (${nodeKey.name})")
    }

    private fun isSceneActorNode(nodeKey: MontageNodeKey): Boolean {
        if (nodeKey.path.isNotEmpty() && montage.clips.any { it.path == nodeKey.path }) return true
        if (nodeKey.path.isEmpty() && montage.clips.any { it.path.lastOrNull()?.name == nodeKey.name }) return true
        val root = currentSceneRoot() ?: return false
        if (nodeKey.path.isNotEmpty()) {
            val node = root.resolveRelative(nodeKey.path)
            if (node != null && !node.isRemoved) return node.modelSource == null
        }
        return false
    }

    private fun isSceneActorName(name: String): Boolean {
        if (montage.clips.any { it.path.lastOrNull()?.name == name }) return true
        val root = currentSceneRoot() ?: return false
        fun search(node: SceneObject): Boolean {
            for (child in node.physicalChildren) {
                if (child.isRemoved || child.isSynthetic || !child.isPersistent) continue
                if (child.name == name) return child.modelSource == null
                if (search(child)) return true
            }
            return false
        }
        return search(root)
    }

    private fun componentGroupPath(key: MontageComponentKey, spec: Any): List<String> {
        val ownerName = key.boneName()
        if (ownerName != null && isSceneActorName(ownerName)) {
            return listOf(ownerName, componentLabel(spec))
        }
        return listOf(componentGroupLabel(key, spec))
    }

    private fun componentGroupLabel(key: MontageComponentKey, spec: Any) =
        "${key.boneName() ?: montageText("model")} (${componentLabel(spec)})"

    private fun windowColor(spec: Any): Color = when (spec) {
        is VfxNodeSpec -> Color("FF8A3D")
        is Sound -> Color("70BCD8")
        is Decal -> Color("C77DDB")
        is Collider -> Color("E05A5A")
        is ChildOf -> Color("E6A94F")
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
        private const val CLIP_WEIGHT = "clip_weight|"
        private const val CLIP_WEIGHTS_GROUP_KEY = "clip_weights"
        private const val SCOPE_CLIPS = "clips"
        private const val SCOPE_BONES = "bones"
        private const val SCOPE_COMPONENTS = "components"

        /** How alike two turns are, as the cosine of half the angle between them, for them to count as the same. */
        private const val SAME_TURN = 0.99999f
        private const val LANE = "lane|"
        private const val ROTATION = "rotation"
        private const val EPSILON = 1e-4f
        private const val KEY_EPSILON = 1e-5f
        private const val MIN_DURATION = 0.1f

        /** How long a stretch added by hand lasts, in seconds, before the author drags it out. */
        private const val NEW_WINDOW = 0.5f

        private val EventColor = Color("E06C75")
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
