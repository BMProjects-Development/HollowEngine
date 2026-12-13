package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.ui.ide.componentLabel
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeAnimationDocument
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

internal data class AnimationComponentKey(
    val path: List<ScenePathSegment>,
    val id: UUID,
) {
    fun boneName(): String? = path.lastOrNull()?.name

    fun pathKey(): String = path.joinToString("/") { "${it.name}#${it.occurrence}" }

    fun storageKey(): String = "${pathKey()}|$id"
}

internal data class AnimationComponentEntry(
    val key: AnimationComponentKey,
    val spec: Any,
    val enabled: Boolean,
    val owned: Boolean,
)

/** What the author picked on the animation's timeline. */
internal sealed interface AnimationPick {
    data class Playback(val pick: PlaybackPick) : AnimationPick
    data class Component(val key: AnimationComponentKey) : AnimationPick
    data class Clip(val id: String) : AnimationPick
}

internal fun SceneAddress.displayName(): String = importedPath.lastOrNull()?.name.orEmpty()

internal fun SceneAddress.storageKey(): String {
    val pathPart = importedPath.joinToString("/") { "${it.name}#${it.occurrence}" }
    return if (instanceId == SceneAddress.SELF) pathPart else "$instanceId/$pathPart"
}

internal fun NodeAnimationTrack.targetAddress(): SceneAddress = target ?: when {
    node.isNotBlank() -> SceneAddress.self(node)
    else -> SceneAddress.self()
}

internal fun parseSceneAddressKey(storage: String): SceneAddress {
    if (storage.isEmpty()) return SceneAddress.self()
    val parts = storage.split('/')
    val firstUuid = runCatching { UUID.fromString(parts.first()) }.getOrNull()
    val instanceId = firstUuid ?: SceneAddress.SELF
    val segParts = if (firstUuid != null) parts.drop(1) else parts
    val segments = segParts.mapNotNull { part ->
        if (part.isEmpty()) return@mapNotNull null
        val hash = part.lastIndexOf('#')
        if (hash <= 0) ScenePathSegment(part, 1)
        else ScenePathSegment(part.substring(0, hash), part.substring(hash + 1).toIntOrNull() ?: 1)
    }
    return SceneAddress(instanceId, segments)
}

internal class AnimationTimelineSession(
    private val document: HollowIdeAnimationDocument,
    private val selfIdProvider: () -> String? = { null },
    private val sceneRoot: () -> SceneObject?,
) : TrackListing {
    val timeline = TimelineController(document.history)

    /** Told when the author picks a block or a marker, or lets go of it. */
    var onPick: ((AnimationPick?) -> Unit)? = null

    /** NLA clip lanes, clipboard, CRUD, and weight curves. */
    val clips = AnimationClipLanes(
        document = document,
        timeline = timeline,
        sceneRoot = sceneRoot,
        selfIdProvider = selfIdProvider,
        onTouchTarget = { path -> touchBone(addressFor(path)) },
        onSyncRequested = { sync(builtScene) },
        onPickClip = { id -> onPick?.invoke(id?.let(AnimationPick::Clip)) },
    )

    /** Events and sections of the animation, on lanes of their own. */
    val playback = PlaybackLanes(
        read = { PlaybackParts(animation.events, animation.sections) },
        duration = { animation.duration },
        edit = { label, mergeKey, change ->
            document.edit(mergeKey = mergeKey, label = UndoLabel(label)) { anim ->
                change(PlaybackParts(anim.events, anim.sections)).let {
                    anim.copy(events = it.events, sections = it.sections)
                }
            }
        },
    )

    private val windows = HashMap<AnimationComponentKey, SegmentLane>()
    private val fieldTargets = HashMap<String, Pair<AnimationComponentKey, String>>()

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
    private val heldBones = mutableStateMapOf<SceneAddress, BonePoseOffset>()
    private val heldVisibility = mutableStateMapOf<SceneAddress, Boolean>()
    private val heldFields = mutableStateMapOf<AnimationComponentKey, Pair<Any, Set<String>>>()
    private val heldComponentEnabled = mutableStateMapOf<AnimationComponentKey, Boolean>()
    private var heldAt by mutableStateOf(Float.NaN)

    private val holding: Boolean get() = !timeline.isPlaying && abs(timeline.currentTime - heldAt) <= EPSILON

    private val heldEdits = HeldEdits(
        document.history,
        read = { Held(heldBones.toMap(), heldVisibility.toMap(), heldFields.toMap(), heldComponentEnabled.toMap()) },
        write = { held ->
            heldBones.clear()
            heldBones.putAll(held.bones)
            heldVisibility.clear()
            heldVisibility.putAll(held.visibility)
            heldFields.clear()
            heldFields.putAll(held.fields)
            heldComponentEnabled.clear()
            heldComponentEnabled.putAll(held.componentEnabled)
        },
        isCurrent = { holding },
    )

    private data class Held(
        val bones: Map<SceneAddress, BonePoseOffset>,
        val visibility: Map<SceneAddress, Boolean>,
        val fields: Map<AnimationComponentKey, Pair<Any, Set<String>>>,
        val componentEnabled: Map<AnimationComponentKey, Boolean>,
    )

    private var suppressCommit = false
    private var builtFor = -1
    private var builtScene: Any? = null
    private var signature: List<Any> = emptyList()

    private val animation: AnimationAsset get() = document.animation

    val time: Float get() = timeline.currentTime

    val isRecording: Boolean get() = timeline.isRecording

    /** The group of each component and bone, by the key [touched] keeps it under. */
    private val groupKeys = HashMap<TrackGroup, String>()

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

        playback.onPick = { pick -> onPick?.invoke(pick?.let(AnimationPick::Playback)) }
        timeline.segmentActions = clips.createSegmentActions()
        timeline.listing = this
        timeline.lanes += clips.rootLane
        timeline.lanes += playback.lanes
        timeline.advance = playback::advance
    }

    /** Builds the tracks again when what they stand for changed under the timeline; the blocks always follow. */
    fun sync(sceneKey: Any? = builtScene) {
        if (builtFor == document.revision && builtScene === sceneKey) return
        builtFor = document.revision
        builtScene = sceneKey
        timeline.workAreaEnd = animation.duration.coerceAtLeast(MIN_DURATION)
        val entries = componentEntries()
        if (signatureOf(entries) != signature || timeline.groups.isEmpty()) load(entries) else refreshSegments()
    }

    fun load(entries: List<AnimationComponentEntry> = componentEntries()) {
        val picked = timeline.selectedKeyframes.mapNotNull { key ->
            val property = timeline.propertyOf(key) ?: return@mapNotNull null
            Triple(property.id, property.curves.indexOfFirst { curve -> curve.keyframes.any { it === key } }, key.time)
        }
        suppressCommit = true
        timeline.groups.clear()
        windows.clear()
        clips.clearObjectLanes()
        groupKeys.clear()
        fieldTargets.clear()

        entries.forEach { entry ->
            val animatable = ComponentFields.animatable(entry.spec)
            val path = componentGroupPath(entry.key, entry.spec)
            val group = timeline.group(path)
            groupKeys[group] = componentKey(entry.key)
            if (entry.owned) group.lanes += windowLane(entry.key)
            val enabledPropertyId = fieldId(entry.key, ComponentFields.ENABLED_PROPERTY)
            fieldTargets[enabledPropertyId] = entry.key to ComponentFields.ENABLED_PROPERTY
            val enabledProperty = timeline.addProperty(
                path,
                AnimProperty(
                    enabledPropertyId,
                    animationText("component_enabled"),
                    TogglePropertyType,
                    if (entry.enabled) 1f else 0f,
                ),
            )
            fill(
                enabledProperty,
                animation.properties.firstOrNull {
                    it.target == sceneTargetOf(entry.key.path) && it.componentId == entry.key.id &&
                        it.property == ComponentFields.ENABLED_PROPERTY
                }?.curves,
            )
            animatable.forEach { field ->
                val propertyId = fieldId(entry.key, field.name)
                fieldTargets[propertyId] = entry.key to field.name
                val property = timeline.addProperty(path, buildProperty(propertyId, field))
                fill(
                    property,
                    animation.properties.firstOrNull {
                        it.target == sceneTargetOf(entry.key.path) && it.componentId == entry.key.id && ComponentFields.fieldName(
                            entry.spec, it.property,
                        ) == field.name
                    }?.curves,
                )
            }
        }

        bonesShown().forEach(::addBone)
        clips.addObjectLanes { path ->
            val actorAddress = addressFor(path)
            addBone(actorAddress)
            val key = boneKey(actorAddress)
            val existing = groupKeys.entries.firstOrNull { it.value == key }?.key
            if (existing != null) existing else {
                val label = if (path.size == 1) path.last().name else AnimationClipCatalog.pathDisplayLabel(path)
                timeline.group(listOf(label)).also { groupKeys[it] = key }
            }
        }
        clips.addWeightTracks(
            registerGroup = { group -> groupKeys[group] = CLIP_WEIGHTS_GROUP_KEY },
            fillProperty = ::fill,
        )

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

    fun componentEntries(rootOverride: SceneObject? = sceneRoot()): List<AnimationComponentEntry> {
        val entries = ArrayList<AnimationComponentEntry>()
        val ownedKeys = HashSet<AnimationComponentKey>()
        val root = rootOverride?.takeUnless { it.isRemoved || it.scene.isClosed }

        for (sceneOp in animation.sceneOps) {
            val op = sceneOp.op as? PrefabOp.SetComponent ?: continue
            val key = AnimationComponentKey(op.path, op.id)
            if (!ownedKeys.add(key)) continue
            val value = root?.let { PrefabEvaluator.readComponentResolvingSelf(op.component, it) }
                ?: runCatching { SceneComponentData.readPrefab(op.component) }.getOrNull() ?: continue
            if (ComponentDescriptorRegistry.descriptorOrNull(value.data::class) == null) continue
            entries += AnimationComponentEntry(key, value.data, value.enabled, owned = true)
        }

        if (root != null) {
            fun walk(node: SceneObject, path: List<ScenePathSegment>) {
                if (node.isRemoved) return
                for ((id, spec) in node.persistedComponents()) {
                    if (isHiddenComponent(spec)) continue
                    val key = AnimationComponentKey(path, id)
                    if (key in ownedKeys) continue
                    entries += AnimationComponentEntry(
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

    fun componentEntry(key: AnimationComponentKey, rootOverride: SceneObject? = sceneRoot()): AnimationComponentEntry? =
        componentEntries(rootOverride).firstOrNull { it.key == key }

    fun keyedSpec(key: AnimationComponentKey, base: Any): Any {
        timeline.observeKeys()
        val keyTarget = sceneTargetOf(key.path)
        val matching = animation.properties.filter { it.target == keyTarget && it.componentId == key.id }
        return ComponentFields.driveAll(base, matching, timeline.currentTime, 1f)
    }

    fun shownSpec(key: AnimationComponentKey, base: Any): Any {
        val keyed = keyedSpec(key, base)
        if (!holding) return keyed
        val (heldSpec, heldNames) = heldFields[key] ?: return keyed
        return ComponentFields.copy(heldSpec, keyed, heldNames) ?: keyed
    }

    fun ownedSceneOp(key: AnimationComponentKey): AnimationSceneOp? = animation.sceneOps.firstOrNull {
        (it.op as? PrefabOp.SetComponent)?.let { op -> op.path == key.path && op.id == key.id } == true
    }

    fun addComponent(path: List<ScenePathSegment>, spec: Any): AnimationComponentKey? {
        val data = SceneComponentData.encode(spec, enabled = true) ?: return null
        val id = UUID.randomUUID()
        val key = AnimationComponentKey(path, id)
        document.edit(label = UndoLabel("hollowengine.gui.rig_editor.attach")) { anim ->
            anim.copy(sceneOps = anim.sceneOps + AnimationSceneOp(PrefabOp.SetComponent(path, id, data)))
        }
        touchComponent(key)
        return key
    }

    fun removeComponent(key: AnimationComponentKey) {
        document.edit(label = UndoLabel(animationKey("remove_attachment"))) { anim ->
            anim.copy(
                sceneOps = anim.sceneOps.filterNot {
                    val op = it.op as? PrefabOp.SetComponent ?: return@filterNot false
                    op.path == key.path && op.id == key.id
                },
                properties = anim.properties.filterNot { it.target == sceneTargetOf(key.path) && it.componentId == key.id },
            )
        }
        heldFields.remove(key)
        heldComponentEnabled.remove(key)
    }

    /** Whether [ComponentFields.ENABLED_PROPERTY] of component [key] currently has keyframes. */
    fun isComponentEnabledAnimated(key: AnimationComponentKey): Boolean =
        isAnimated(key, ComponentFields.ENABLED_PROPERTY)

    /** Keyed runtime enabled state of component [key] at the playhead, falling back to [baseEnabled]. */
    fun keyedComponentEnabled(key: AnimationComponentKey, baseEnabled: Boolean): Boolean {
        timeline.observeKeys()
        val keyTarget = sceneTargetOf(key.path)
        val track = animation.properties.firstOrNull {
            it.target == keyTarget && it.componentId == key.id && it.property == ComponentFields.ENABLED_PROPERTY
        } ?: return baseEnabled
        return ComponentFields.evaluateEnabled(track, timeline.currentTime, baseEnabled)
    }

    /** Shown enabled state of component [key] at the playhead (held override > keyed track > authored [baseEnabled]). */
    fun shownComponentEnabled(key: AnimationComponentKey, baseEnabled: Boolean): Boolean {
        val keyed = keyedComponentEnabled(key, baseEnabled)
        if (!holding) return keyed
        return heldComponentEnabled[key] ?: keyed
    }

    /** Toggles keyframing of component [key]'s enabled state at the playhead. */
    fun toggleComponentEnabled(key: AnimationComponentKey) {
        val entry = componentEntry(key) ?: return
        touchComponent(key)
        val shown = shownComponentEnabled(key, entry.enabled)
        toggle(fieldId(key, ComponentFields.ENABLED_PROPERTY), floatArrayOf(if (shown) 1f else 0f))
        if (isComponentEnabledAnimated(key)) heldComponentEnabled.remove(key)
    }

    /** Edits component [key]'s enabled flag: keys while recording, holds if animated, otherwise edits authored state. */
    fun editComponentEnabled(key: AnimationComponentKey, entry: AnimationComponentEntry, enabled: Boolean) {
        val shown = shownComponentEnabled(key, entry.enabled)
        if (shown == enabled) return
        if (isRecording) {
            touchComponent(key)
            val track = propertyOf(fieldId(key, ComponentFields.ENABLED_PROPERTY)) ?: return
            heldComponentEnabled.remove(key)
            val was = if (keyedComponentEnabled(key, entry.enabled)) 1f else 0f
            val now = if (enabled) 1f else 0f
            pinned += track.id
            hidden -= track.id
            timeline.recordKeys(track, mapOf(0 to now), floatArrayOf(was))
            commit()
            applyListing()
            return
        }
        if (isComponentEnabledAnimated(key)) {
            touchComponent(key)
            beginHold()
            heldEdits.record { heldComponentEnabled[key] = enabled }
            return
        }
        val encoded = SceneComponentData.encode(entry.spec, enabled) ?: return
        document.edit(mergeKey = "comp-en-${key.storageKey()}") { anim ->
            val replaced = anim.sceneOps.any {
                val op = it.op as? PrefabOp.SetComponent ?: return@any false
                op.path == key.path && op.id == key.id
            }
            val ops = if (replaced) {
                anim.sceneOps.map { sceneOp ->
                    val op = sceneOp.op as? PrefabOp.SetComponent
                    if (op != null && op.path == key.path && op.id == key.id) {
                        sceneOp.copy(op = op.copy(component = encoded))
                    } else sceneOp
                }
            } else {
                anim.sceneOps + AnimationSceneOp(PrefabOp.SetComponent(key.path, key.id, encoded))
            }
            anim.copy(sceneOps = ops)
        }
    }

    /**
     * Atomically records `CONSTANT` keyframes at the playhead to attach [ChildOf] component [key] to [targetAddress]
     * while keeping [node]'s world transform visually unchanged across the transition.
     */
    fun attachChildOfKeepingPose(
        node: SceneObject,
        key: AnimationComponentKey,
        entry: AnimationComponentEntry,
        targetAddress: SceneAddress,
    ): Boolean {
        val computed = ChildOfKeepPose.computeAttachOffsets(node, targetAddress) ?: return false
        val baseSpec = entry.spec as? ChildOf ?: ChildOf()
        val keyedSpecNow = keyedSpec(key, baseSpec) as? ChildOf ?: baseSpec
        val wasEnabled = keyedComponentEnabled(key, entry.enabled)
        touchComponent(key)

        val enabledProp = propertyOf(fieldId(key, ComponentFields.ENABLED_PROPERTY)) ?: return false
        val posProp = propertyOf(fieldId(key, "positionOffset"))
        val rotProp = propertyOf(fieldId(key, "rotationOffset"))
        val scaleProp = propertyOf(fieldId(key, "scaleOffset"))

        val t = timeline.currentTime
        document.beginGesture()
        try {
            if (baseSpec.target != targetAddress) {
                val updatedBase = baseSpec.copy(target = targetAddress)
                val encoded = SceneComponentData.encode(updatedBase, entry.enabled)
                if (encoded != null) {
                    document.edit(label = UndoLabel(animationKey("child_of_attach_keep_pose"))) { anim ->
                        val replaced = anim.sceneOps.any {
                            val op = it.op as? PrefabOp.SetComponent ?: return@any false
                            op.path == key.path && op.id == key.id
                        }
                        val ops = if (replaced) {
                            anim.sceneOps.map { sceneOp ->
                                val op = sceneOp.op as? PrefabOp.SetComponent
                                if (op != null && op.path == key.path && op.id == key.id) {
                                    sceneOp.copy(op = op.copy(component = encoded))
                                } else sceneOp
                            }
                        } else {
                            anim.sceneOps + AnimationSceneOp(PrefabOp.SetComponent(key.path, key.id, encoded))
                        }
                        anim.copy(sceneOps = ops)
                    }
                }
            }
            timeline.edit(UndoLabel(animationKey("child_of_attach_keep_pose"))) {
                recordConstantTransition(enabledProp, t, floatArrayOf(1f), floatArrayOf(if (wasEnabled) 1f else 0f))
                posProp?.let {
                    recordConstantTransition(
                        it,
                        t,
                        floatArrayOf(computed.positionOffset.x, computed.positionOffset.y, computed.positionOffset.z),
                        floatArrayOf(keyedSpecNow.positionOffset.x, keyedSpecNow.positionOffset.y, keyedSpecNow.positionOffset.z),
                    )
                }
                rotProp?.let {
                    recordConstantTransition(
                        it,
                        t,
                        floatArrayOf(computed.rotationOffset.x, computed.rotationOffset.y, computed.rotationOffset.z),
                        floatArrayOf(keyedSpecNow.rotationOffset.x, keyedSpecNow.rotationOffset.y, keyedSpecNow.rotationOffset.z),
                    )
                }
                scaleProp?.let {
                    recordConstantTransition(
                        it,
                        t,
                        floatArrayOf(computed.scaleOffset.x, computed.scaleOffset.y, computed.scaleOffset.z),
                        floatArrayOf(keyedSpecNow.scaleOffset.x, keyedSpecNow.scaleOffset.y, keyedSpecNow.scaleOffset.z),
                    )
                }
            }
            heldFields.remove(key)
            heldComponentEnabled.remove(key)
        } finally {
            document.endGesture()
        }
        commit()
        applyListing()
        return true
    }

    /**
     * Atomically records `CONSTANT` keyframes at the playhead to disable [ChildOf] component [key] and bake
     * [node]'s current world transform into its `POSITION`/`ROTATION`/`SCALE` tracks with zero visual jump.
     */
    fun detachChildOfKeepingPose(
        node: SceneObject,
        key: AnimationComponentKey,
        entry: AnimationComponentEntry,
    ): Boolean {
        val desiredLocal = ChildOfKeepPose.computeDetachLocalTransform(node) ?: return false
        val restOffset = ChildOfKeepPose.computeRestRelativeOffset(node, desiredLocal)
        val address = addressFor(node)
        touchComponent(key)
        touchBone(address)

        val enabledProp = propertyOf(fieldId(key, ComponentFields.ENABLED_PROPERTY)) ?: return false
        val posProp = propertyOf(boneId(address, NodeTrackProperty.POSITION)) ?: return false
        val rotProp = propertyOf(boneId(address, NodeTrackProperty.ROTATION)) ?: return false
        val scaleProp = propertyOf(boneId(address, NodeTrackProperty.SCALE)) ?: return false

        val wasEnabled = keyedComponentEnabled(key, entry.enabled)
        val wasPos = keyedValue(address, NodeTrackProperty.POSITION)
        val wasRot = keyedValue(address, NodeTrackProperty.ROTATION)
        val wasScale = keyedValue(address, NodeTrackProperty.SCALE)

        val t = timeline.currentTime
        document.beginGesture()
        try {
            timeline.edit(UndoLabel(animationKey("child_of_detach_keep_pose"))) {
                recordConstantTransition(enabledProp, t, floatArrayOf(0f), floatArrayOf(if (wasEnabled) 1f else 0f))
                recordConstantTransition(
                    posProp,
                    t,
                    floatArrayOf(restOffset.position.x, restOffset.position.y, restOffset.position.z),
                    floatArrayOf(wasPos.x, wasPos.y, wasPos.z),
                )
                recordConstantTransition(
                    rotProp,
                    t,
                    floatArrayOf(restOffset.rotationEulerDeg.x, restOffset.rotationEulerDeg.y, restOffset.rotationEulerDeg.z),
                    floatArrayOf(wasRot.x, wasRot.y, wasRot.z),
                )
                recordConstantTransition(
                    scaleProp,
                    t,
                    floatArrayOf(restOffset.scale.x, restOffset.scale.y, restOffset.scale.z),
                    floatArrayOf(wasScale.x, wasScale.y, wasScale.z),
                )
            }
            heldComponentEnabled.remove(key)
            heldBones.remove(address)
        } finally {
            document.endGesture()
        }
        commit()
        applyListing()
        return true
    }

    private fun recordConstantTransition(
        property: AnimProperty<*>,
        time: Float,
        values: FloatArray,
        previous: FloatArray,
    ) {
        pinned += property.id
        hidden -= property.id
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

    fun editComponentSpec(
        key: AnimationComponentKey,
        entry: AnimationComponentEntry,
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

        document.edit(mergeKey = mergeKey ?: "comp-${key.storageKey()}") { anim ->
            val replaced = anim.sceneOps.any {
                val op = it.op as? PrefabOp.SetComponent ?: return@any false
                op.path == key.path && op.id == key.id
            }
            val ops = if (replaced) {
                anim.sceneOps.map { sceneOp ->
                    val op = sceneOp.op as? PrefabOp.SetComponent
                    if (op != null && op.path == key.path && op.id == key.id) {
                        sceneOp.copy(op = op.copy(component = encoded))
                    } else sceneOp
                }
            } else {
                anim.sceneOps + AnimationSceneOp(PrefabOp.SetComponent(key.path, key.id, encoded))
            }
            anim.copy(sceneOps = ops)
        }
    }

    fun addressFor(path: List<ScenePathSegment>, fallbackName: String = ""): SceneAddress {
        val name = path.lastOrNull()?.name ?: fallbackName
        if (path.isEmpty()) return if (name.isNotBlank()) SceneAddress.self(name) else SceneAddress.self()
        val insideNestedModel = enclosingNestedActorName(path) != null
        if (!insideNestedModel && animation.nodes.any { it.target == null && it.node == name }) {
            return SceneAddress.self(name)
        }
        return SceneAddress(SceneAddress.SELF, path)
    }

    fun addressFor(node: SceneObject, rootOverride: SceneObject? = currentSceneRoot()): SceneAddress {
        val fallbackName = if (node.modelSource != null) node.poseName else node.name
        val root = rootOverride?.takeUnless { it.isRemoved || it.scene.isClosed }
        if (root == null || node === root) return SceneAddress.self(fallbackName)
        return addressFor(PrefabOpEditor.relativePath(root, node), fallbackName)
    }

    private fun addBone(address: SceneAddress) {
        if (propertyOf(boneId(address, NodeTrackProperty.POSITION)) != null) return
        val groupPath = nodeGroupPath(address)
        val group = timeline.group(groupPath)
        groupKeys[group] = boneKey(address)
        NodeTrackProperty.entries.forEach { property ->
            if (property == NodeTrackProperty.WEIGHTS) return@forEach
            val rest = property.rest
            val id = boneId(address, property)
            val name = animationText("bone_${property.name.lowercase()}")
            val track = timeline.addProperty(
                groupPath,
                when (property) {
                    NodeTrackProperty.ENABLED -> AnimProperty(id, name, TogglePropertyType, rest)
                    NodeTrackProperty.ROTATION -> AnimProperty(
                        id, name, RotationPropertyType(RotationMode.EULER), Vec3f(rest, rest, rest),
                    )

                    else -> AnimProperty(id, name, TranslationPropertyType(), Vec3f(rest, rest, rest))
                },
            )
            fill(
                track,
                animation.nodes.firstOrNull { it.targetAddress() == address && it.property == property }?.curves,
            )
        }
    }

    /** Whether [address] is enabled in the animation at the playhead. */
    fun isBoneShown(address: SceneAddress): Boolean {
        timeline.observeKeys()
        if (holding) heldVisibility[address]?.let { return it }
        val track = propertyOf(boneId(address, NodeTrackProperty.ENABLED)) ?: return true
        @Suppress("UNCHECKED_CAST") return (track as AnimProperty<Float>).valueAt(timeline.currentTime) >= 0.5f
    }

    /** Keys whether [address] is enabled at the playhead. */
    fun keyBoneShown(address: SceneAddress, shown: Boolean) {
        if (!timeline.isRecording) return
        touchBone(address)
        val track = propertyOf(boneId(address, NodeTrackProperty.ENABLED)) ?: return
        heldVisibility.remove(address)
        val was = if (isBoneShown(address)) 1f else 0f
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
        components: Collection<AnimationComponentKey>,
        selectedComponent: AnimationComponentKey? = null,
    ) {
        val nodeAddress = path.takeIf { it.isNotEmpty() }?.let { addressFor(it) }
        pickedGroup = selectedComponent?.let(::componentKey) ?: nodeAddress?.let(::boneKey)
        selection = buildSet {
            nodeAddress?.let { add(boneKey(it)) }
            components.forEach { add(componentKey(it)) }
        }
        nodeAddress?.let(::touchBone)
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
                    val address = addressFor(childPath, if (node.modelSource != null) node.poseName else node.name)
                    if (address.displayName().isNotBlank()) addBone(address)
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
    fun touchComponent(key: AnimationComponentKey) {
        touch(componentKey(key))
    }

    /** Keeps the rows of [address] on the timeline, now that the author picked it, building them the first time. */
    fun touchBone(address: SceneAddress) {
        addBone(address)
        touch(boneKey(address))
    }

    /** Keeps the group under [key] on the timeline, and brings back the tracks of it the author had closed. */
    private fun touch(key: String) {
        val group = groupKeys.entries.firstOrNull { it.value == key }?.key
        val reopened = group?.properties?.any { hidden.remove(it.id) } == true
        if (touched.add(key) || reopened) applyListing()
    }

    /** Whether [field] of [key] has keys. */
    fun isAnimated(key: AnimationComponentKey, field: String): Boolean {
        timeline.observeKeys()
        return propertyOf(fieldId(key, field)).isKeyed()
    }

    /** Reveals and pins [field] of component [key] on the timeline. */
    fun focusField(key: AnimationComponentKey, field: String) {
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
    fun drivenValue(key: AnimationComponentKey, field: String, baseSpec: Any): VfxDrivenValue? {
        timeline.observeKeys()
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
                    target = sceneTargetOf(key.path),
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
    fun toggle(key: AnimationComponentKey, field: String) {
        val shown = componentEntry(key)?.let { shownSpec(key, it.spec) }
        val values = shown?.let { ComponentFields.read(it, field) }
        toggle(fieldId(key, field), values)
        if (isAnimated(key, field)) releaseField(key, field)
    }

    /** Whether [address] has held pose or visibility edits waiting at the playhead. */
    fun hasHeldBone(address: SceneAddress): Boolean {
        if (!holding) return false
        if (address in heldVisibility) return true
        val held = heldBones[address] ?: return false
        return PoseParts.any { property ->
            val heldValue = when (property) {
                NodeTrackProperty.POSITION -> held.position
                NodeTrackProperty.ROTATION -> held.rotation.eulerDegreesXyz()
                NodeTrackProperty.SCALE -> held.scale
                NodeTrackProperty.ENABLED, NodeTrackProperty.WEIGHTS -> Vec3f.ZERO
            }
            val keyed = keyedValue(address, property)
            abs(heldValue.x - keyed.x) > EPSILON || abs(heldValue.y - keyed.y) > EPSILON || abs(heldValue.z - keyed.z) > EPSILON
        }
    }

    /** Whether component [key] has held animatable field or enabled edits waiting at the playhead. */
    fun hasHeldComponent(key: AnimationComponentKey): Boolean =
        holding && (key in heldFields || key in heldComponentEnabled)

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

    fun isBoneAnimated(address: SceneAddress, property: NodeTrackProperty): Boolean {
        timeline.observeKeys()
        return propertyOf(boneId(address, property)).isKeyed()
    }

    /** True when any transform or visibility track on [address] currently has keyframes in this animation. */
    fun isBoneAnimated(address: SceneAddress): Boolean =
        PoseParts.any { isBoneAnimated(address, it) } || isBoneAnimated(address, NodeTrackProperty.ENABLED)

    fun toggleBone(address: SceneAddress, property: NodeTrackProperty) {
        touchBone(address)
        val values = if (property == NodeTrackProperty.ENABLED) {
            floatArrayOf(if (isBoneShown(address)) 1f else 0f)
        } else {
            val current = boneValue(address, property)
            floatArrayOf(current.x, current.y, current.z)
        }
        toggle(boneId(address, property), values)
        if (property == NodeTrackProperty.ENABLED && isBoneAnimated(address, property)) {
            heldVisibility.remove(address)
        } else if (!hasHeldBone(address)) {
            heldBones.remove(address)
        }
    }

    /** Where the animation has [property] of [address] at the playhead: what is held there, what its keys say, or rest. */
    fun boneValue(address: SceneAddress, property: NodeTrackProperty): Vec3f {
        val held = heldBones[address]?.takeIf { holding }
        if (held != null) when (property) {
            NodeTrackProperty.POSITION -> return held.position
            NodeTrackProperty.ROTATION -> return held.rotation.eulerDegreesXyz()
            NodeTrackProperty.SCALE -> return held.scale
            else -> Unit
        }
        return keyedValue(address, property)
    }

    /** What the keys of [property] of [address] say at the playhead, or rest, whatever is held over them. */
    private fun keyedValue(address: SceneAddress, property: NodeTrackProperty): Vec3f {
        timeline.observeKeys()
        val time = timeline.currentTime
        val rest = Vec3f(property.rest, property.rest, property.rest)
        val track = propertyOf(boneId(address, property)) ?: return rest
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

    /**
     * Keys [pose] of [address] at the playhead in the parts it differs from the keys there, what was held of it
     * included, and lets go of the hold, so the keys show.
     */
    fun keyPose(address: SceneAddress, pose: BonePoseOffset) {
        keyBone(address, NodeTrackProperty.POSITION, pose.position)
        val turned = eulerRotationXyz(keyedValue(address, NodeTrackProperty.ROTATION))
        if (abs(turned.dot(pose.rotation)) < SAME_TURN) {
            keyBone(address, NodeTrackProperty.ROTATION, pose.rotation.eulerDegreesXyz())
        }
        keyBone(address, NodeTrackProperty.SCALE, pose.scale)
        heldBones.remove(address)
    }

    /** Shows or hides [address]: keyed while the timeline records, held until the playhead moves otherwise. */
    fun editBoneShown(address: SceneAddress, shown: Boolean) {
        if (timeline.isRecording) return keyBoneShown(address, shown)
        touchBone(address)
        beginHold()
        heldEdits.record { heldVisibility[address] = shown }
    }

    /** Holds [pose] of [address] at the playhead while keys are not recorded. */
    fun holdBone(address: SceneAddress, pose: BonePoseOffset) {
        touchBone(address)
        beginHold()
        heldEdits.record { heldBones[address] = pose }
    }

    /** Holds [names] of [spec] at [key] at the playhead over what the tracks write. */
    fun holdFields(key: AnimationComponentKey, spec: Any, names: Collection<String>) {
        touchComponent(key)
        beginHold()
        heldEdits.record { heldFields[key] = spec to (heldFields[key]?.second.orEmpty() + names) }
    }

    /** [asset] with any held bones and component fields at the playhead applied for preview playback. */
    fun withHeldAnimation(asset: AnimationAsset): AnimationAsset {
        if (!holding) return asset
        var result = asset
        if (heldBones.isNotEmpty() || heldVisibility.isNotEmpty()) {
            val held = heldBones.flatMap { (address, pose) ->
                listOf(
                    fixedTrack(address, NodeTrackProperty.POSITION, pose.position),
                    fixedTrack(address, NodeTrackProperty.ROTATION, pose.rotation.eulerDegreesXyz()),
                    fixedTrack(address, NodeTrackProperty.SCALE, pose.scale),
                )
            } + heldVisibility.map { (address, shown) ->
                val flag = if (shown) 1f else 0f
                fixedTrack(address, NodeTrackProperty.ENABLED, Vec3f(flag, flag, flag))
            }
            val replaced = held.mapTo(HashSet()) { it.targetAddress() to it.property }
            result =
                result.copy(nodes = result.nodes.filterNot { (it.targetAddress() to it.property) in replaced } + held)
        }
        if (heldFields.isNotEmpty() || heldComponentEnabled.isNotEmpty()) {
            val entries = componentEntries().associateBy { it.key }
            val updatedOps = result.sceneOps.toMutableList()
            val heldTrackKeys = HashSet<Pair<AnimationComponentKey, String>>()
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
            val heldEnabledTracks = heldComponentEnabled.map { (key, enabled) ->
                heldTrackKeys += key to ComponentFields.ENABLED_PROPERTY
                PropertyAnimationTrack(
                    target = sceneTargetOf(key.path),
                    componentId = key.id,
                    property = ComponentFields.ENABLED_PROPERTY,
                    curves = listOf(TrackCurve(0, true, listOf(CurveKey(0f, if (enabled) 1f else 0f, CurveInterpolation.CONSTANT)))),
                )
            }
            val filteredTracks = result.properties.filterNot { track ->
                val id = track.componentId ?: return@filterNot false
                (AnimationComponentKey(track.target?.selfPathOrEmpty().orEmpty(), id) to track.property) in heldTrackKeys
            } + heldEnabledTracks
            result = result.copy(sceneOps = updatedOps, properties = filteredTracks)
        }
        return result
    }

    private fun fixedTrack(address: SceneAddress, property: NodeTrackProperty, value: Vec3f) = NodeAnimationTrack(
        node = address.displayName(),
        property = property,
        curves = listOf(value.x, value.y, value.z).mapIndexed { channel, axis ->
            TrackCurve(channel, true, listOf(CurveKey(0f, axis)))
        },
        target = address.takeUnless { it.isSelfRoot },
    )

    /** Lets go of what is held for [field] of [key], now that it is keyed. */
    private fun releaseField(key: AnimationComponentKey, field: String) {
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
        heldComponentEnabled.clear()
        heldAt = Float.NaN
    }

    /** Starts holding at the playhead, letting go of what was held at another time. */
    private fun beginHold() {
        if (!holding) {
            heldBones.clear()
            heldVisibility.clear()
            heldFields.clear()
            heldComponentEnabled.clear()
        }
        heldAt = timeline.currentTime
    }

    /** Keys [value] for [property] of [address] at the playhead, in the channels it changes. */
    fun keyBone(address: SceneAddress, property: NodeTrackProperty, value: Vec3f) {
        if (!timeline.isRecording) return
        touchBone(address)
        val track = propertyOf(boneId(address, property)) ?: return
        val now = keyedValue(address, property)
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
    fun keyPicked(path: List<ScenePathSegment>, picked: AnimationComponentKey?, parts: KeyParts = KeyParts.ALL) {
        val entry = picked?.let { componentEntry(it) }
        val nodeAddress = if (entry == null && path.isNotEmpty()) addressFor(path) else null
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

            nodeAddress != null -> {
                touchBone(nodeAddress)
                PoseParts.filter(parts::covers).mapNotNull { property ->
                    val value = boneValue(nodeAddress, property)
                    propertyOf(boneId(nodeAddress, property))?.let { it to floatArrayOf(value.x, value.y, value.z) }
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
        if (nodeAddress != null && !hasHeldBone(nodeAddress)) {
            heldBones.remove(nodeAddress)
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
        clips.rootLane.isFiltered = !clipsVisibleByScope || (onlySelectedState && laneKey(clips.rootLane) !in selection)
        playback.lanes.forEach { lane ->
            lane.isFiltered = !clipsVisibleByScope || (onlySelectedState && laneKey(lane) !in selection)
        }
    }

    private fun applyListing(group: TrackGroup) {
        group.isSelected = pickedGroup != null && groupKeys[group] == pickedGroup
        group.children.forEach(::applyListing)
        val key = groupKeys[group]
        val hasObjectClipLane = group.lanes.any(clips::isObjectClipLane)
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
            lane.isListed = if (clips.isObjectClipLane(lane)) {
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
            val keyTarget = sceneTargetOf(key.path)
            val current = animation.properties.firstOrNull {
                it.target == keyTarget && it.componentId == key.id && it.property == field
            }
            property.stored()?.let {
                current?.copy(curves = it) ?: PropertyAnimationTrack(
                    target = keyTarget,
                    componentId = key.id,
                    property = field,
                    curves = it,
                )
            }
        }
        val bones = properties.mapNotNull { property ->
            val (address, kind) = parseBone(property.id) ?: return@mapNotNull null
            val current = animation.nodes.firstOrNull { it.targetAddress() == address && it.property == kind }
            property.stored()?.let {
                current?.copy(curves = it) ?: NodeAnimationTrack(
                    node = address.displayName(),
                    property = kind,
                    curves = it,
                    target = address.takeUnless { addr -> addr.isSelfRoot },
                )
            }
        }
        val preservedWeights = animation.nodes.filter { it.property == NodeTrackProperty.WEIGHTS }
        val nextNodes = bones + preservedWeights
        val nextClips = clips.collectUpdatedClips(::propertyOf)
        val duration = timeline.workAreaEnd
        if (tracks == animation.properties && nextNodes == animation.nodes && nextClips == animation.clips && duration == animation.duration) return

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
        clips.refreshSegments()
        val entries = componentEntries().associateBy { it.key }
        windows.forEach { (key, lane) ->
            val sceneOp = ownedSceneOp(key) ?: return@forEach
            val label = entries[key]?.let { componentLabel(it.spec) } ?: key.id.toString().substringBefore('-')
            val color = entries[key]?.let { windowColor(it.spec) } ?: EventColor
            lane.segments.clear()
            sceneOp.windows.forEachIndexed { index, window ->
                val end = window.end ?: animation.duration
                lane.segments += TimelineSegment(
                    id = "$INDEXED$index", start = window.start, length = (end - window.start).coerceAtLeast(0f),
                    label = label, color = color,
                )
            }
        }
        val lanes = clips.allLanes + playback.lanes + windows.values
        val again = pickedIds.mapNotNull { id ->
            lanes.firstNotNullOfOrNull { lane ->
                lane.segments.firstOrNull { it.id == id }?.let { TimelineController.SegmentPick(lane, it) }
            }
        }
        timeline.selectSegments(again, additive = false, notify = again.isEmpty() && pickedIds.isNotEmpty())
    }

    internal fun currentSceneRoot(): SceneObject? = sceneRoot()?.takeUnless { it.isRemoved || it.scene.isClosed }

    private fun windowLane(key: AnimationComponentKey) =
        SegmentLane("window-${key.storageKey()}", animationText("lane_window"), exclusive = true).also { lane ->
            lane.onEdit = { segment ->
                segment.index()?.let { index ->
                    editWindow(key, index) { AnimationWindow(segment.start, segment.end.openEnded()) }
                }
            }
            lane.onSelect = { segment -> onPick?.invoke(segment?.let { AnimationPick.Component(key) }) }
            lane.menu = { time, segment -> windowMenu(key, time, segment) }
            windows[key] = lane
        }

    private fun windowMenu(key: AnimationComponentKey, time: Float, segment: TimelineSegment?): List<UiDropdownItem> {
        val index = segment?.index()
        val sceneOp = ownedSceneOp(key) ?: return emptyList()
        return buildList {
            if (index == null) {
                add(UiDropdownItem(animationText("add_window")) { addWindow(key, time) })
            } else {
                add(
                    UiDropdownItem(animationText("split_window")) {
                        editSceneOp(key) { owned ->
                            val window = owned.windows.getOrNull(index) ?: return@editSceneOp owned
                            val next = owned.windows.toMutableList()
                            next[index] = AnimationWindow(window.start, time)
                            next.add(index + 1, AnimationWindow(time, window.end))
                            owned.copy(windows = next)
                        }
                    },
                )
                add(
                    UiDropdownItem(animationText("remove_window"), enabled = sceneOp.windows.size > 1) {
                        editSceneOp(key) { owned ->
                            owned.copy(windows = owned.windows.filterIndexed { at, _ -> at != index })
                        }
                    },
                )
            }
            add(
                UiDropdownItem(animationText("remove_attachment"), separatorBefore = true) {
                    removeComponent(key)
                },
            )
        }
    }

    /** Hangs the component at [key] once more, from [time] for a short while. */
    fun addWindow(key: AnimationComponentKey, time: Float) = editSceneOp(key) { owned ->
        val end = (time + NEW_WINDOW).coerceAtMost(animation.duration)
        owned.copy(windows = (owned.windows + AnimationWindow(time, end.openEnded())).sortedBy { it.start })
    }

    fun editWindow(key: AnimationComponentKey, index: Int, change: (AnimationWindow) -> AnimationWindow) =
        editSceneOp(key) { owned ->
            owned.copy(windows = owned.windows.mapIndexed { at, window -> if (at == index) change(window) else window })
        }

    private fun editSceneOp(key: AnimationComponentKey, change: (AnimationSceneOp) -> AnimationSceneOp) {
        document.edit(label = UndoLabel(animationKey("edit_window"))) { anim ->
            anim.copy(sceneOps = anim.sceneOps.map { sceneOp ->
                val op = sceneOp.op as? PrefabOp.SetComponent
                if (op != null && op.path == key.path && op.id == key.id) change(sceneOp) else sceneOp
            })
        }
    }

    /** The end of a stretch, or none when it runs to the end of the animation. */
    private fun Float.openEnded(): Float? = takeIf { it < animation.duration - EPSILON }

    private fun TimelineSegment.index(): Int? = id.removePrefix(INDEXED).toIntOrNull()

    /** The nodes/bones that have rows: the ones the animation keys, and the ones the author picked. */
    private fun bonesShown(): List<SceneAddress> =
        (animation.nodes.map(NodeAnimationTrack::targetAddress) + touched.filter { it.startsWith(BONE) }
            .map { parseSceneAddressKey(it.removePrefix(BONE)) }).distinct()

    /** What the tracks depend on: which components, bones, and clip target paths there are and what they offer. */
    private fun signatureOf(entries: List<AnimationComponentEntry>): List<Any> = listOf(
        entries.map { entry ->
            listOf(
                entry.key,
                entry.owned,
                ComponentFields.animatable(entry.spec).map { it.name to it.kind },
            )
        },
        animation.nodes.map(NodeAnimationTrack::targetAddress).distinct(),
        AnimationClipCatalog.collectAnimatableActorPaths(currentSceneRoot()),
        animation.clips.map { it.target }.distinct(),
        animation.clips.filter { it.weightCurve.isNotEmpty() }.map { listOf(it.id, it.clip, it.start) },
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

    private fun fieldId(key: AnimationComponentKey, field: String) = "$FIELD${key.storageKey()}|$field"
    private fun boneId(address: SceneAddress, property: NodeTrackProperty) =
        "$BONE${address.storageKey()}|${property.name}"

    private fun componentKey(key: AnimationComponentKey) = "$FIELD${key.storageKey()}"
    private fun boneKey(address: SceneAddress) = "$BONE${address.storageKey()}"
    private fun laneKey(lane: SegmentLane) = "$LANE${lane.id}"

    private fun parseBone(id: String): Pair<SceneAddress, NodeTrackProperty>? {
        if (!id.startsWith(BONE)) return null
        val storage = id.removePrefix(BONE).substringBeforeLast('|')
        val property = NodeTrackProperty.entries.firstOrNull { it.name == id.substringAfterLast('|') } ?: return null
        return parseSceneAddressKey(storage) to property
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
                return if (prefix.size == 1) node.name else AnimationClipCatalog.pathDisplayLabel(prefix)
            }
        }
        return null
    }

    private fun nodeGroupPath(address: SceneAddress): List<String> {
        val path = address.importedPath
        val name = address.displayName()
        val parentActor = enclosingNestedActorName(path)
        if (parentActor != null) {
            val leaf = if (isSceneActorNode(address)) name else "${animationText("bone")} ($name)"
            return listOf(parentActor, leaf)
        }
        if (isSceneActorNode(address)) {
            val label = if (path.size > 1) AnimationClipCatalog.pathDisplayLabel(path) else name
            return listOf(label)
        }
        return listOf("${animationText("bone")} ($name)")
    }

    private fun isSceneActorNode(address: SceneAddress): Boolean {
        val path = address.importedPath
        if (path.isNotEmpty() && animation.clips.any { it.target == address }) return true
        val root = currentSceneRoot() ?: return false
        val node = if (address.instanceId == SceneAddress.SELF) {
            if (path.isEmpty()) null else root.resolveRelative(path)
        } else {
            root.resolveAddress(address)
        }
        return node != null && !node.isRemoved && node.modelSource == null
    }

    private fun isSceneActorName(name: String): Boolean {
        if (animation.clips.any { it.target?.importedPath?.lastOrNull()?.name == name }) return true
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

    private fun componentGroupPath(key: AnimationComponentKey, spec: Any): List<String> {
        val ownerName = key.boneName()
        if (ownerName != null && isSceneActorName(ownerName)) {
            return listOf(ownerName, componentLabel(spec))
        }
        return listOf(componentGroupLabel(key, spec))
    }

    private fun componentGroupLabel(key: AnimationComponentKey, spec: Any) =
        "${key.boneName() ?: animationText("model")} (${componentLabel(spec)})"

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
