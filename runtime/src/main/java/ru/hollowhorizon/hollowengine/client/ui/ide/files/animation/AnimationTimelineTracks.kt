package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import ru.hollowhorizon.hollowengine.client.ui.ide.componentLabel
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.client.ui.ide.files.EditableAnimation
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.*
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.models.poseName
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngineOrNull
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.vfx.VfxEmitterSpec
import ru.hollowhorizon.hollowengine.generated.Lang

internal fun SceneAddress.displayName(): String = path.lastOrNull().orEmpty()

internal fun SceneAddress.storageKey(): String {
    val pathPart = if (isScene) "%scene" else path.trackPath()
    return when {
        owner != null -> "owner:$owner:$relative/$pathPart"
        relative -> pathPart
        else -> "abs:$pathPart"
    }
}

internal fun NodeAnimationTrack.targetAddress(): SceneAddress = target ?: when {
    node.isNotBlank() -> SceneAddress.self(node)
    else -> SceneAddress.self()
}

internal fun List<String>.trackPath() = joinToString("/") {
    it.replace("%", "%25").replace("/", "%2F").replace("|", "%7C").replace(":", "%3A")
}

internal fun PropertyAnimationTrack.componentKey(): AnimationComponentKey? {
    val id = componentId ?: return null
    val address = target
    if (address != null && !address.relative) return null
    return AnimationComponentKey(address?.path.orEmpty(), id, address?.isScene == true, address?.owner)
}

internal const val FIELD = "field|"
internal const val BONE = "bone|"
internal const val AUDIO = "audio"
internal const val CLIP_WEIGHTS_GROUP_KEY = "clip_weights"
internal const val EPSILON = 1e-4f
internal const val KEY_EPSILON = 1e-5f

internal fun AnimProperty<*>?.isKeyed(): Boolean = this?.curves?.any { it.keyframes.isNotEmpty() } == true
internal fun fieldId(key: AnimationComponentKey, field: String) = "$FIELD${key.storageKey()}|$field"
internal fun boneId(address: SceneAddress, property: NodeTrackProperty) =
    "$BONE${address.storageKey()}|${property.name}"

internal fun componentKey(key: AnimationComponentKey) = "$FIELD${key.storageKey()}"
internal fun boneKey(address: SceneAddress) = "$BONE${address.storageKey()}"

/** Binds editor properties to typed addresses. Display IDs are never parsed back into scene paths. */
internal class AnimationTimelineTracks(
    private val timeline: TimelineController,
    private val document: EditableAnimation,
    private val clips: AnimationClipLanes,
    private val attachments: AnimationAttachments,
    private val audio: AnimationAudioLanes,
    val colors: AnimationColorTracks,
) {
    private val animation get() = document.animation
    var restValue: (SceneAddress, NodeTrackProperty) -> Vec3f? = { _, _ -> null }
    private val valueTypes = mutableMapOf<String, String>()
    private val properties = linkedMapOf<String, AnimProperty<*>>()
    private val bones = linkedMapOf<Pair<SceneAddress, NodeTrackProperty>, AnimProperty<*>>()
    val fieldTargets = linkedMapOf<String, Pair<AnimationComponentKey, String>>()
    val volumeOwners = mutableMapOf<String, SceneAddress>()
    val groupKeys = hashMapOf<TrackGroup, String>()
    private val boneGroups = hashMapOf<SceneAddress, TrackGroup>()
    private val specs = hashMapOf<AnimationComponentKey, Any>()

    fun selectedChannels(): ClipSelection? {
        val picked = timeline.selectedKeyframes.toSet()
        if (picked.isEmpty() || timeline.selectedSegments.isNotEmpty()) return null
        val nodes = mutableMapOf<Int, ClipKeys>()
        val fields = mutableMapOf<Int, ClipKeys>()
        val types = mutableMapOf<Int, String>()
        var count = 0
        fun channels(property: AnimProperty<*>): ClipKeys = buildMap {
            if (timeline.isLocked(property)) return@buildMap
            property.curves.forEachIndexed { channel, curve ->
                val selected = curve.keyframes.indices.filterTo(linkedSetOf()) { curve.keyframes[it] in picked }
                count += selected.size
                if (selected.isNotEmpty()) put(channel, selected)
            }
        }
        for ((index, track) in animation.nodes.withIndex()) {
            val bound = bones[track.targetAddress() to track.property] ?: continue
            val selected = channels(bound)
            if (selected.isNotEmpty()) nodes[index] = selected
        }
        for ((index, track) in animation.properties.withIndex()) {
            val key = track.componentKey() ?: continue
            val spec = specs[key] ?: continue
            val id = fieldId(key, ComponentFields.fieldName(spec, track.property))
            val selected = channels(properties[id] ?: continue)
            if (selected.isNotEmpty()) {
                fields[index] = selected
                types[index] = valueTypes.getValue(id)
            }
        }
        if (count != picked.size) return null
        return ClipSelection(picked.minOf { it.time }, picked.maxOf { it.time }, nodes, fields, types)
    }

    fun specOf(key: AnimationComponentKey) = specs[key]

    fun propertyOf(id: String) = properties[id]

    fun load(entries: List<AnimationComponentEntry>, touched: Collection<SceneAddress>) {
        val previous = properties.toMap()
        val groups = groupKeys.entries.associate { (group, key) -> key to group }
        timeline.groups.clear()
        attachments.clearLanes()
        clips.clearObjectLanes()
        groupKeys.clear()
        volumeOwners.clear()
        boneGroups.clear()
        fieldTargets.clear()
        properties.clear()
        valueTypes.clear()
        bones.clear()
        specs.clear()
        colors.clear()

        for (entry in entries) specs[entry.key] = entry.spec
        val byComponent = animation.properties.groupBy(PropertyAnimationTrack::componentKey)
        for (entry in entries) {
            val key = entry.key
            val group = group(componentGroupPath(key, entry.spec), componentKey(key))
            group.sourceName = ComponentRegistry.typeOf(entry.spec)?.id?.path?.substringAfterLast('/')
            if (entry.owned) group.lanes += attachments.windowLane(key)
            val stored = byComponent[key].orEmpty().associateBy { ComponentFields.fieldName(entry.spec, it.property) }
            fun add(name: String, property: AnimProperty<*>, field: ComponentFields.Field? = null) {
                val track = stored[name]
                val type = field?.type
                if (track != null && track.valueType.isNotEmpty() && track.valueType != type?.id) return
                val steps = when (type) {
                    is DiscreteType<*> -> {
                        if (!track?.curves.isNullOrEmpty()) return
                        track?.discrete.orEmpty().map { key ->
                            key.copy(value = key.value.boundTo(type, field.schema, field.current) ?: return)
                        }
                    }
                    else -> {
                        if (!track?.discrete.isNullOrEmpty()) return
                        null
                    }
                }
                valueTypes[property.id] = type?.id.orEmpty()
                track?.editing?.let { property.restoreEditing(it) }
                fieldTargets[property.id] = key to name
                group.properties += property
                if (steps == null) return fill(property, track?.curves)
                properties[property.id] = property
                val curve = property.curves.single()
                curve.isVisible = track?.discreteVisible ?: true
                val keys = steps.associateBy { it.time }
                curve.keyframes.addAll(keys.values.sortedBy { it.time }.map { Keyframe(it.time, it.value) })
            }
            val enabled = ComponentFields.ENABLED_PROPERTY
            add(enabled, AnimProperty(
                fieldId(key, enabled), animationText(if (entry.spec is VfxEmitterSpec) "emitter_enabled" else "component_enabled"),
                TogglePropertyType, entry.enabled.channel(),
            ))
            for (field in colors.bind(key, entry.spec, stored)) {
                add(field.name, buildProperty(key, fieldId(key, field.name), field), field)
            }
        }

        val byNode = animation.nodes.groupBy(NodeAnimationTrack::targetAddress)
        for (address in byNode.keys + touched) addBone(address, byNode[address].orEmpty())
        clips.addObjectLanes { path ->
            val address = addressFor(path)
            addBone(address, byNode[address].orEmpty())
        }
        audio.volumeTracks { owner, clip ->
            val path = listOf(animationText("audio_gain"))
            val group = timeline.group(path)
            groupKeys[group] = AUDIO
            val property = timeline.addProperty(path, AnimProperty(
                id = "audio|${clip.id}", name = clip.title(), type = FloatPropertyType(animationText("audio_gain")),
                defaultValue = clip.playback.volume,
            ))
            volumeOwners[property.id] = owner
            fill(property, listOf(TrackCurve(0, true, clip.volumeCurve.map { it.copy(time = it.time + clip.start) })))
        }
        clips.addWeightTracks(
            registerGroup = { group -> groupKeys[group] = CLIP_WEIGHTS_GROUP_KEY },
            fillProperty = ::fill,
        )
        for ((group, key) in groupKeys) {
            val old = groups[key] ?: continue
            group.isLocked = old.isLocked
            group.isCollapsed = old.isCollapsed
            group.isPinned = old.isPinned
            group.isVisible = old.isVisible
        }
        restoreEditorState(previous)
    }

    private fun restoreEditorState(previous: Map<String, AnimProperty<*>>) {
        val curves = mutableMapOf<ChannelCurve, ChannelCurve>()
        val keys = mutableMapOf<Keyframe, Keyframe>()
        val picked = timeline.selectedKeyframes.toMutableSet()
        timeline.selectedHandles.mapTo(picked) { it.keyframe }
        for ((id, property) in properties) {
            val old = previous[id] ?: continue
            property.isLocked = old.isLocked
            property.isPinned = old.isPinned
            property.isVisible = old.isVisible
            old.curves.forEachIndexed { index, curve ->
                val current = property.curves.getOrNull(index) ?: return@forEachIndexed
                curves[curve] = current
                current.isListed = curve.isListed
                if (picked.isEmpty()) return@forEachIndexed
                val selected = curve.keyframes.filter { it in picked }
                if (selected.isEmpty()) return@forEachIndexed
                val byTime = current.keyframes.associateBy { it.time }
                for (key in selected) byTime[key.time]?.let { keys[key] = it }
            }
        }
        fun <T : Any> MutableList<T>.remap(resolve: (T) -> T?) {
            if (isEmpty()) return
            val next = mapNotNull(resolve)
            clear()
            addAll(next)
        }
        timeline.focusedCurves.remap(curves::get)
        timeline.targetTracks.remap(curves::get)
        timeline.selectedKeyframes.remap(keys::get)
        timeline.selectedHandles.remap { handle -> keys[handle.keyframe]?.let { handle.copy(keyframe = it) } }
    }

    private fun group(path: List<String>, key: String): TrackGroup {
        var group = timeline.group(path)
        var suffix = 2
        while (group in groupKeys && groupKeys[group] != key) {
            group = timeline.group(path.dropLast(1) + "${path.last()} (${suffix++})")
        }
        groupKeys[group] = key
        return group
    }

    fun addBone(address: SceneAddress, stored: List<NodeAnimationTrack> = emptyList()): TrackGroup =
        boneGroups[address] ?: bindBone(address, boneTracks(address, stored), stored)

    private fun boneTracks(address: SceneAddress, stored: List<NodeAnimationTrack> = emptyList()) = NodeTrackProperty.entries
        .filter { if (address.isScene) it == NodeTrackProperty.POSITION || it == NodeTrackProperty.ROTATION
            else it != NodeTrackProperty.WEIGHTS }
        .associateWith { property ->
            val rest = property.rest
            val initial = restValue(address, property)
            val id = boneId(address, property)
            val name = animationText("bone_${property.name.lowercase()}")
            when (property) {
                NodeTrackProperty.ENABLED -> AnimProperty(id, name, TogglePropertyType, rest)
                NodeTrackProperty.ROTATION -> {
                    val format = stored.firstOrNull { it.property == property }?.rotationChannels ?: RotationChannels.XYZ
                    val type = if (format == RotationChannels.XYZ) RotationPropertyType() else ViewRotationType(format)
                    AnimProperty(id, name, type, initial ?: Vec3f.ZERO)
                }
                else -> AnimProperty(id, name, TranslationPropertyType(), initial ?: Vec3f(rest, rest, rest))
            }
        }

    private fun bindBone(
        address: SceneAddress, entries: Map<NodeTrackProperty, AnimProperty<*>>, stored: List<NodeAnimationTrack>,
    ): TrackGroup {
        val group = group(nodeGroupPath(address), boneKey(address))
        boneGroups[address] = group
        for ((property, track) in entries) {
            group.properties += track
            bones[address to property] = track
            val source = stored.firstOrNull { it.property == property }
            source?.editing?.let(track::restoreEditing)
            fill(track, source?.curves)
        }
        return group
    }

    /** Plan missing bone rows without changing the scene or the track list during menu composition. */
    fun pasteTracks(address: SceneAddress): Map<NodeTrackProperty, PasteTrack> {
        if (address in boneGroups) {
            return NodeTrackProperty.entries.mapNotNull { property ->
                bones[address to property]?.let { property to PasteTrack(it) }
            }.toMap()
        }
        var groups: List<TrackGroup> = timeline.groups
        for (parent in nodeGroupPath(address).dropLast(1)) {
            val group = groups.firstOrNull { it.nameState == parent } ?: break
            if (group.isLocked) return emptyMap()
            groups = group.children
        }
        val entries = boneTracks(address)
        val attach: () -> Unit = { bindBone(address, entries, emptyList()) }
        return entries.mapValues { PasteTrack(it.value, attach) }
    }

    /** Leave unavailable components, unsupported fields and morph tracks in their original order. */
    fun commit() {
        val fields = fieldTargets.entries.associateTo(linkedMapOf()) { (id, target) -> target to properties.getValue(id) }
        val nextProperties = buildList {
            for (track in animation.properties) {
                val key = track.componentKey()
                val spec = specs[key]
                if (key == null || spec == null) {
                    add(track)
                    continue
                }
                val bound = fields.remove(key to ComponentFields.fieldName(spec, track.property))
                if (bound == null) add(track)
                else bound.storedField(if (key.isScene) track.copy(target = key.target) else track)?.let(::add)
            }
            for ((target, bound) in fields) {
                val (key, field) = target
                bound.storedField(PropertyAnimationTrack(key.target, key.id, field))?.let(::add)
            }
        }
        val pending = bones.toMutableMap()
        val nextNodes = buildList {
            for (track in animation.nodes) {
                val bound = pending.remove(track.targetAddress() to track.property)
                if (bound == null) add(track)
                else bound.stored(track.curves)?.let { add(track.copy(curves = it, editing = bound.editing())) }
            }
            for ((target, bound) in pending) {
                val curves = bound.stored() ?: continue
                val (address, property) = target
                add(NodeAnimationTrack(address.displayName(), property, curves, target = address.takeUnless { it.isSelfRoot },
                    editing = bound.editing(), rotationChannels = (bound.type as? ViewRotationType)?.format ?: RotationChannels.XYZ))
            }
        }
        val nextClips = clips.collectUpdatedClips(::propertyOf)
        val sounds = animation.audio.map { track ->
            track.copy(clips = track.clips.map { clip ->
                val curve = propertyOf("audio|${clip.id}")?.curves?.firstOrNull()
                if (curve == null) clip else clip.copy(volumeCurve = curve.keyframes.map {
                    val key = it.toStored(curve)
                    key.copy(time = (key.time - clip.start).coerceIn(0f, clip.length ?: animation.duration))
                }.sortedBy { it.time })
            })
        }
        document.edit(recorded = false) {
            it.copy(clips = nextClips, audio = sounds, properties = nextProperties, nodes = nextNodes, duration = timeline.workAreaEnd)
        }
    }

    fun addressFor(path: List<String>, fallbackName: String = ""): SceneAddress {
        val name = path.lastOrNull() ?: fallbackName
        if (path.isEmpty()) return if (name.isNotBlank()) SceneAddress.self(name) else SceneAddress.self()
        val insideNestedModel = enclosingNestedActorName(path) != null
        if (!insideNestedModel && animation.nodes.any { it.target == null && it.node == name }) {
            return SceneAddress.self(name)
        }
        return SceneAddress.self(path)
    }

    fun addressFor(node: SceneObject, rootOverride: SceneObject? = clips.currentSceneRoot()): SceneAddress {
        val fallbackName = if (node.modelSource != null) node.poseName else node.name
        val root = rootOverride?.takeUnless { it.isRemoved || it.scene.isClosed }
        if (root == null || node === root) return SceneAddress.self(fallbackName)
        return addressFor(PrefabOpEditor.relativePath(root, node), fallbackName)
    }

    private fun buildProperty(key: AnimationComponentKey, propertyId: String, field: ComponentFields.Field): AnimProperty<*> {
        val values = field.values
        return when (field.kind) {
            ComponentFields.Kind.DISCRETE -> AnimProperty(
                propertyId, field.name, DiscretePropertyType(field.name, field.current) { value, set ->
                    DiscreteKeyEditor(propertyId, field, clips.currentSceneRoot(), key.path, value, set)
                }, checkNotNull(field.discrete),
            )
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
                if (field.name.contains("rotation", ignoreCase = true)) RotationPropertyType(RotationMode.EULER)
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
        properties[property.id] = property
        curves?.forEach { stored ->
            val curve = property.curves.getOrNull(stored.channel) ?: return@forEach
            curve.expression = stored.expression
            curve.isVisible = stored.visible
            stored.keys.forEach { key -> curve.keyframes.add(key.toEditor()) }
            curve.sort()
        }
    }

    private fun AnimProperty<*>.storedField(track: PropertyAnimationTrack): PropertyAnimationTrack? {
        val typeId = valueTypes.getValue(id)
        if (type !is DiscretePropertyType) return stored(track.curves)?.let {
            track.copy(curves = it, valueType = typeId, editing = editing())
        }
        val curve = curves.single()
        if (curve.keyframes.isEmpty()) return null
        return track.copy(
            discrete = curve.keyframes.map { DiscreteKey(it.time, checkNotNull(it.discrete)) },
            discreteVisible = curve.isVisible,
            editing = editing(),
            valueType = typeId,
        )
    }

    private fun AnimProperty<*>.stored(original: List<TrackCurve> = emptyList()): List<TrackCurve>? {
        val result = mutableListOf<TrackCurve>()
        for ((channel, curve) in curves.withIndex()) {
            if (curve.keyframes.isEmpty() && curve.expression.isBlank()) continue
            result += TrackCurve(channel, curve.isVisible, curve.keyframes.map { it.toStored(curve) },
                expression = curve.expression)
        }
        original.filterTo(result) { it.channel !in curves.indices }
        return result.takeIf { it.isNotEmpty() }
    }

    /** Returns the enclosing nested actor/model name when [path] addresses a bone strictly inside a child model. */
    private fun enclosingNestedActorName(path: List<String>): String? {
        if (path.size <= 1) return null
        val root = clips.currentSceneRoot() ?: return null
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
        address.owner?.let { id ->
            val label = attachments.actorLabels[id] ?: Lang.Hollowengine.Gui.Ide.Objects.Participant.MISSING.lang
            return listOf(label) + if (address.isScene) listOf(animationText("scene_motion"))
            else listOf(attachments.actors[id]?.name ?: animationText("model")) + address.path
        }
        if (address.isScene) return listOf(animationText("scene_motion"))
        val path = address.path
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
        val path = address.path
        if (path.isNotEmpty() && animation.clips.any { it.target == address }) return true
        val root = clips.currentSceneRoot() ?: return false
        val node = if (address.relative) {
            if (path.isEmpty()) null else root.resolveRelative(path)
        } else {
            root.resolveAddress(address)
        }
        return node != null && !node.isRemoved && node.modelSource == null
    }

    private fun componentGroupPath(key: AnimationComponentKey, spec: Any): List<String> {
        if (key.owner != null) return nodeGroupPath(requireNotNull(key.target)) + componentLabel(spec)
        if (key.isScene) return listOf(Lang.Hollowengine.Gui.Ide.Windows.SCENE.lang, componentLabel(spec))
        val address = SceneAddress.self(key.path)
        if (key.path.isNotEmpty() && isSceneActorNode(address)) return nodeGroupPath(address) + componentLabel(spec)
        return listOf("${key.boneName() ?: animationText("model")} (${componentLabel(spec)})")
    }
}
