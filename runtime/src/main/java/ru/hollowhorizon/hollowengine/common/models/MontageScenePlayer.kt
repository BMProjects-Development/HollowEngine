package ru.hollowhorizon.hollowengine.common.models

import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.sounds.Sound
import ru.hollowhorizon.hollowengine.common.utils.math.MutableQuatF
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.eulerRotationXyz
import ru.hollowhorizon.hollowengine.common.vfx.VfxComponent
import java.nio.charset.StandardCharsets
import java.util.*
import kotlin.reflect.KClass
import ru.hollowhorizon.hollowengine.common.attachments.components.Model as LegacyModel

/**
 * Plays active [MontageMoment] actions directly onto a live [SceneObject] subtree using the
 * standard scene API (`create(..., persistent = false)`, `setSceneSource(...)`,
 * `attach(..., persistent = false)`, `setComponent(..., persist = false)`, `setEnabled(..., persist = false)`,
 * `setLocalTransform(..., persist = false)`) for both general [MontageSceneOp]s and legacy attachments.
 */
internal class MontageScenePlayer {
    private data class SpawnedNode(val node: SceneObject, val parent: SceneObject)

    private data class AttachedComponent(val node: SceneObject, val id: UUID, val type: KClass<*>)

    private data class ComponentKey(val node: SceneObject, val id: UUID)

    private data class LegacyBucket(val target: SceneAddress?, val bone: String?, val rigId: String)

    private data class LegacyAttachmentKey(
        val target: SceneAddress?,
        val bone: String?,
        val rigId: String,
        val occurrence: Int,
    ) {
        fun deterministicId(prefix: String): UUID {
            val raw = "$prefix:${target?.toString().orEmpty()}\u0000${bone.orEmpty()}\u0000$rigId\u0000$occurrence"
            return UUID.nameUUIDFromBytes(raw.toByteArray(StandardCharsets.UTF_8))
        }
    }

    private val spawnedNodes = LinkedHashMap<UUID, SpawnedNode>()
    private val spawnedNodeByPath = LinkedHashMap<String, UUID>()
    private val attachedComponents = LinkedHashMap<ComponentKey, AttachedComponent>()
    private val modifiedComponents = LinkedHashSet<ComponentKey>()
    private val overriddenComponentEnabled = LinkedHashSet<ComponentKey>()
    private val overriddenNodeEnabled = LinkedHashSet<SceneObject>()
    private val overriddenNodePoses = LinkedHashSet<SceneObject>()
    private val overriddenModelVisibility = LinkedHashMap<SceneObject, Boolean>()

    val isActive: Boolean
        get() = spawnedNodes.isNotEmpty() || attachedComponents.isNotEmpty() || modifiedComponents.isNotEmpty() || overriddenComponentEnabled.isNotEmpty() || overriddenNodeEnabled.isNotEmpty() || overriddenNodePoses.isNotEmpty() || overriddenModelVisibility.isNotEmpty()

    fun apply(root: SceneObject, target: PoseTarget?, moments: List<MontageMoment>) {
        if (root.isRemoved || root.scene.isClosed) {
            dropClearedReferences()
            return
        }
        if (moments.isEmpty()) {
            if (isActive) clear()
            return
        }

        val frameSpawned = LinkedHashSet<UUID>()
        val frameAttached = LinkedHashSet<ComponentKey>()
        val frameModified = LinkedHashSet<ComponentKey>()
        val frameComponentEnabled = LinkedHashSet<ComponentKey>()
        val frameNodeEnabled = LinkedHashSet<SceneObject>()
        val frameNodePoses = LinkedHashSet<SceneObject>()
        val createdByName = LinkedHashMap<String, SceneObject>()

        applySceneOps(
            root = root,
            moments = moments,
            frameSpawned = frameSpawned,
            frameAttached = frameAttached,
            frameModified = frameModified,
            frameComponentEnabled = frameComponentEnabled,
            frameNodeEnabled = frameNodeEnabled,
            frameNodePoses = frameNodePoses,
        )
        applyLegacyCreatedNodes(root, target, moments, frameSpawned, createdByName)
        applyLegacyAttachments(root, target, moments, createdByName, frameSpawned, frameAttached)
        applyDrivenTracks(root, target, moments, createdByName, frameModified)
        val frameModelVis = applyBoneVisibility(root, target, moments, createdByName, frameNodeEnabled)

        restoreModelVisibility(frameModelVis)
        restoreNodeEnabled(frameNodeEnabled)
        restoreNodePoses(frameNodePoses)
        restoreComponentEnabled(frameComponentEnabled)
        restoreModifiedComponents(frameModified)
        detachStaleComponents(frameAttached)
        removeStaleNodes(frameSpawned)
    }

    fun clear() {
        restoreModelVisibility(emptySet())
        restoreNodeEnabled(emptySet())
        restoreNodePoses(emptySet())
        restoreComponentEnabled(emptySet())
        restoreModifiedComponents(emptySet())
        detachStaleComponents(emptySet())
        removeStaleNodes(emptySet())
        spawnedNodeByPath.clear()
    }

    private fun applySceneOps(
        root: SceneObject,
        moments: List<MontageMoment>,
        frameSpawned: MutableSet<UUID>,
        frameAttached: MutableSet<ComponentKey>,
        frameModified: MutableSet<ComponentKey>,
        frameComponentEnabled: MutableSet<ComponentKey>,
        frameNodeEnabled: MutableSet<SceneObject>,
        frameNodePoses: MutableSet<SceneObject>,
    ) {
        val createdByPath = HashMap<List<ScenePathSegment>, SceneObject>()
        for (moment in moments) {
            for (sceneOp in moment.montage.sceneOps) {
                if (!sceneOp.isActive(moment.time)) continue
                when (val op = sceneOp.op) {
                    is PrefabOp.AddNode -> {
                        val parent = resolveOpNode(root, op.parent, createdByPath) ?: continue
                        val pose = op.pose?.let(SceneTreeData::readPose)
                        val node = ensureSpawnedNode(
                            parent = parent,
                            id = op.id,
                            preferredName = op.name,
                            source = null,
                            pose = pose,
                            enabled = op.enabled,
                            frameSpawned = frameSpawned,
                        ) ?: continue
                        createdByPath[op.parent + ScenePathSegment(node.name, 1)] = node
                    }

                    is PrefabOp.MountPrefab -> {
                        val parent = resolveOpNode(root, op.parent, createdByPath) ?: continue
                        val source = SceneSource(op.prefab)
                        if (parent.hasSourceCycle(source)) continue
                        val pose = op.pose?.let(SceneTreeData::readPose)
                        val node = ensureSpawnedNode(
                            parent = parent,
                            id = op.id,
                            preferredName = op.name,
                            source = source,
                            pose = pose,
                            enabled = op.enabled,
                            frameSpawned = frameSpawned,
                        ) ?: continue
                        createdByPath[op.parent + ScenePathSegment(node.name, 1)] = node
                    }

                    is PrefabOp.SetPose -> {
                        val node = resolveOpNode(root, op.path, createdByPath) ?: continue
                        val pose = SceneTreeData.readPose(op.pose) ?: continue
                        node.setLocalTransform(pose, persist = false)
                        if (node.isPersistent && node.modelSource == null) frameNodePoses += node
                    }

                    is PrefabOp.SetEnabled -> {
                        val node = resolveOpNode(root, op.path, createdByPath) ?: continue
                        if (node.isPersistent) frameNodeEnabled += node
                        node.setEnabled(op.enabled, persist = false)
                    }

                    is PrefabOp.SetComponent -> {
                        val node = resolveOpNode(root, op.path, createdByPath) ?: continue
                        val value = PrefabEvaluator.readComponentResolvingSelf(op.component, root) ?: continue
                        if (!node.accepts(value.data, persistent = false)) continue
                        val key = ComponentKey(node, op.id)
                        val existing = node.component(op.id)
                        if (existing == null) {
                            node.attach(value.data, op.id, value.enabled, persistent = false)
                            attachedComponents[key] = AttachedComponent(node, op.id, value.data::class)
                            frameAttached += key
                        } else if (key in attachedComponents || !node.isComponentPersistent(op.id)) {
                            if (existing::class == value.data::class) {
                                node.setComponent(op.id, value.data, persist = false)
                                node.setComponentEnabled(op.id, value.enabled, persist = false)
                                if (key in attachedComponents) frameAttached += key
                            }
                        } else if (existing::class == value.data::class) {
                            node.setComponent(op.id, value.data, persist = false)
                            node.setComponentEnabled(op.id, value.enabled, persist = false)
                            frameModified += key
                            frameComponentEnabled += key
                        }
                    }

                    is PrefabOp.RemoveComponent -> {
                        val node = resolveOpNode(root, op.path, createdByPath) ?: continue
                        val existing = node.component(op.id) ?: continue
                        val key = ComponentKey(node, op.id)
                        if (!node.isComponentPersistent(op.id)) {
                            attachedComponents.remove(key)
                            node.detach(op.id)
                        } else {
                            node.setComponentEnabled(op.id, false, persist = false)
                            frameComponentEnabled += key
                        }
                    }
                }
            }
        }
    }

    private fun applyLegacyCreatedNodes(
        root: SceneObject,
        target: PoseTarget?,
        moments: List<MontageMoment>,
        frameSpawned: MutableSet<UUID>,
        createdByName: MutableMap<String, SceneObject>,
    ) {
        val origins = LinkedHashMap<String, RigBoneOrigin>()
        for (moment in moments) origins.putAll(moment.montage.createdNodes)
        if (origins.isEmpty()) return

        for ((name, origin) in orderCreatedNodes(origins)) {
            if (resolvePersistentNode(root, target, null, name) != null) continue
            val parentNode = if (origin.parent == null) {
                root
            } else {
                resolveNode(root, target, null, origin.parent, createdByName) ?: continue
            }
            if (parentNode.isRemoved) continue

            val id = spawnedNodeByPath.getOrPut("created:$name") {
                legacyNodeId("hollowengine:montage_node:$name")
            }
            val node = ensureSpawnedNode(
                parent = parentNode,
                id = id,
                preferredName = name,
                source = null,
                pose = null,
                enabled = null,
                frameSpawned = frameSpawned,
            ) ?: continue
            createdByName[name] = node

            var drivenOrigin = origin
            val relativeTracks = ArrayList<Pair<Float, MontageBoneTrack>>()
            for (moment in moments) {
                for (track in moment.montage.bones) {
                    if (track.property == MontageBoneProperty.VISIBLE) continue
                    val matches = if (track.target != null) {
                        resolveNode(root, target, track.target, track.bone, createdByName) === node
                    } else {
                        track.bone == name
                    }
                    if (!matches) continue
                    if (track.absoluteOrigin) {
                        drivenOrigin = drivenOrigin.applyTrack(track.property, track.curves, moment.time, 1f)
                    } else {
                        relativeTracks += moment.time to track
                    }
                }
                for (track in moment.montage.tracks) {
                    if (track.migratedNode != name) continue
                    val property = legacyPlacementProperty(track.property) ?: continue
                    val curves = if (property == MontageBoneProperty.SCALE) {
                        track.curves.firstOrNull { it.channel == 0 }
                            ?.let { curve -> List(3) { curve.copy(channel = it) } }.orEmpty()
                    } else {
                        track.curves
                    }
                    drivenOrigin = drivenOrigin.applyTrack(property, curves, moment.time, 1f)
                }
            }

            val transform = drivenOrigin.localTransform()
            for ((time, track) in relativeTracks) {
                val value = track.valueAt(time)
                when (track.property) {
                    MontageBoneProperty.POSITION -> {
                        transform.translation.set(Vec3f(transform.translation) + value)
                        transform.markDirty()
                    }

                    MontageBoneProperty.ROTATION -> {
                        transform.rotation.set(MutableQuatF(transform.rotation).mul(eulerRotationXyz(value)).norm())
                        transform.markDirty()
                    }

                    MontageBoneProperty.SCALE -> {
                        transform.scale.set(Vec3f(transform.scale) * value)
                        transform.markDirty()
                    }

                    MontageBoneProperty.VISIBLE -> Unit
                }
            }

            if (!transform.hasSamePoseAs(node.localTransform)) {
                node.setLocalTransform(transform, persist = false)
            }
        }
    }

    private fun applyLegacyAttachments(
        root: SceneObject,
        target: PoseTarget?,
        moments: List<MontageMoment>,
        createdByName: Map<String, SceneObject>,
        frameSpawned: MutableSet<UUID>,
        frameAttached: MutableSet<ComponentKey>,
    ) {
        val occurrences = HashMap<LegacyBucket, Int>()
        for (moment in moments) {
            for (attachment in moment.montage.attachments) {
                val baseSpec = windowedSpec(attachment, moment.time) ?: continue
                val rigId = attachment.spec.rigId
                val bucket = LegacyBucket(attachment.target, attachment.bone, rigId)
                val occurrence = occurrences[bucket] ?: 0
                occurrences[bucket] = occurrence + 1
                val attachmentKey = LegacyAttachmentKey(attachment.target, attachment.bone, rigId, occurrence)

                val matchingTracks = moment.montage.tracks.filter { track ->
                    legacyPlacementProperty(track.property) == null && track.matchesAttachment(attachment)
                }
                val driven = driveTracks(baseSpec, matchingTracks, moment.time, 1f)
                val targetNode = resolveNode(root, target, attachment.target, attachment.bone, createdByName)
                if (targetNode == null || targetNode.isRemoved) continue

                if (driven is LegacyModel) {
                    val modelPath = driven.model
                    val source = SceneSource(modelPath)
                    if (modelPath.isBlank() || targetNode.hasSourceCycle(source)) continue
                    val nodeId = attachmentKey.deterministicId("hollowengine:montage_model")
                    ensureSpawnedNode(
                        parent = targetNode,
                        id = nodeId,
                        preferredName = "montage_model_${driven.id}_$occurrence",
                        source = source,
                        pose = null,
                        enabled = true,
                        frameSpawned = frameSpawned,
                    )
                    continue
                }

                if (!targetNode.accepts(driven, persistent = false)) continue
                val componentId = attachmentKey.deterministicId("hollowengine:montage")
                val key = ComponentKey(targetNode, componentId)
                val existing = attachedComponents[key]
                frameAttached += key
                if (existing != null && existing.node === targetNode && existing.type == driven::class && targetNode.component(
                        componentId
                    ) != null && !targetNode.isComponentPersistent(componentId)
                ) {
                    targetNode.setComponent(componentId, driven, persist = false)
                } else {
                    if (existing != null && !existing.node.isRemoved && !existing.node.scene.isClosed) {
                        existing.node.detach(existing.id)
                    }
                    if (targetNode.component(componentId) == null) {
                        targetNode.attach(driven, componentId, persistent = false)
                        attachedComponents[key] = AttachedComponent(targetNode, componentId, driven::class)
                    }
                }
            }
        }
    }

    private fun applyDrivenTracks(
        root: SceneObject,
        target: PoseTarget?,
        moments: List<MontageMoment>,
        createdByName: Map<String, SceneObject>,
        frameModified: MutableSet<ComponentKey>,
    ) {
        val nextValues = LinkedHashMap<ComponentKey, Any>()
        for (moment in moments) {
            val grouped = LinkedHashMap<ComponentKey, MutableList<MontageTrack>>()
            for (track in moment.montage.tracks) {
                if (legacyPlacementProperty(track.property) != null) continue
                if (moment.montage.attachments.any { track.matchesAttachment(it) }) continue
                val targetNode = resolveNode(root, target, track.target, track.bone, createdByName) ?: continue
                if (targetNode.isRemoved || !targetNode.isPersistent) continue
                val componentId = resolvePersistentComponentId(targetNode, track) ?: continue
                grouped.getOrPut(ComponentKey(targetNode, componentId)) { ArrayList() }.add(track)
            }
            for ((key, tracks) in grouped) {
                val base = nextValues[key] ?: key.node.persistedComponent(key.id) ?: continue
                nextValues[key] = driveTracks(base, tracks, moment.time, moment.weight)
            }
        }
        for ((key, value) in nextValues) {
            if (!key.node.isRemoved && !key.node.scene.isClosed) {
                key.node.setComponent(key.id, value, persist = false)
                frameModified += key
            }
        }
    }

    private fun applyBoneVisibility(
        root: SceneObject,
        target: PoseTarget?,
        moments: List<MontageMoment>,
        createdByName: Map<String, SceneObject>,
        frameNodeEnabled: MutableSet<SceneObject>,
    ): Set<SceneObject> {
        val keyedModels = LinkedHashMap<SceneObject, Boolean>()
        val keyedNodes = LinkedHashMap<SceneObject, Boolean>()
        for (moment in moments) {
            for (track in moment.montage.bones) {
                if (track.property != MontageBoneProperty.VISIBLE) continue
                val node = resolveNode(root, target, track.target, track.bone, createdByName) ?: continue
                if (node.isRemoved) continue
                val visible = track.valueAt(moment.time).x >= 0.5f
                if (node.modelSource != null) {
                    keyedModels[node] = visible
                } else {
                    keyedNodes[node] = visible
                }
            }
        }
        for ((node, visible) in keyedModels) {
            overriddenModelVisibility.getOrPut(node) { node.modelVisible }
            if (node.modelVisible != visible) node.setModelVisibility(visible)
        }
        for ((node, visible) in keyedNodes) {
            if (node.isPersistent) frameNodeEnabled += node
            node.setEnabled(visible, persist = false)
        }
        return keyedModels.keys
    }

    private fun ensureSpawnedNode(
        parent: SceneObject,
        id: UUID,
        preferredName: String,
        source: SceneSource?,
        pose: TrsTransformF?,
        enabled: Boolean?,
        frameSpawned: MutableSet<UUID>,
    ): SceneObject? {
        if (parent.isRemoved || parent.scene.isClosed) return null
        val existing = spawnedNodes[id]
        val node = if (existing != null && !existing.node.isRemoved && existing.parent === parent) {
            existing.node
        } else {
            if (existing != null && !existing.node.isRemoved && !existing.node.scene.isClosed) {
                existing.node.remove()
            }
            if (parent.scene.resolve(SceneAddress(id)) != null) return null
            val uniqueName = PrefabOpApplier.uniqueChildName(parent, preferredName, persistent = false)
            parent.create(uniqueName, id, persistent = false).also {
                spawnedNodes[id] = SpawnedNode(it, parent)
            }
        }
        frameSpawned += id
        if (pose != null && !pose.hasSamePoseAs(node.localTransform)) {
            node.setLocalTransform(pose, persist = false)
        }
        if (enabled != null && node.enabled != enabled) {
            node.setEnabled(enabled, persist = false)
        }
        if (node.sceneSource != source) {
            node.setSceneSource(source)
        }
        return node
    }

    private fun resolveOpNode(
        root: SceneObject,
        path: List<ScenePathSegment>,
        createdByPath: Map<List<ScenePathSegment>, SceneObject>,
    ): SceneObject? {
        if (path.isEmpty()) return root
        return createdByPath[path]?.takeUnless { it.isRemoved } ?: root.resolveRelative(path)
            ?.takeUnless { it.isRemoved }
    }

    private fun restoreModelVisibility(keep: Set<SceneObject>) {
        if (overriddenModelVisibility.isEmpty()) return
        for (node in overriddenModelVisibility.keys.filter { it !in keep }) {
            val previous = overriddenModelVisibility.remove(node) ?: continue
            if (!node.isRemoved && !node.scene.isClosed) node.setModelVisibility(previous)
        }
    }

    private fun restoreNodeEnabled(keep: Set<SceneObject>) {
        if (overriddenNodeEnabled.isNotEmpty()) {
            for (node in overriddenNodeEnabled.filter { it !in keep }.toList()) {
                overriddenNodeEnabled.remove(node)
                if (!node.isRemoved && !node.scene.isClosed) {
                    node.setEnabled(node.persistedNodeEnabled, persist = false)
                }
            }
        }
        overriddenNodeEnabled.addAll(keep)
    }

    private fun restoreNodePoses(keep: Set<SceneObject>) {
        if (overriddenNodePoses.isEmpty()) {
            overriddenNodePoses.addAll(keep)
            return
        }
        for (node in overriddenNodePoses.filter { it !in keep }.toList()) {
            overriddenNodePoses.remove(node)
            if (!node.isRemoved && !node.scene.isClosed) {
                node.setLocalTransform(node.persistedPose, persist = false)
            }
        }
        overriddenNodePoses.addAll(keep)
    }

    private fun restoreComponentEnabled(keep: Set<ComponentKey>) {
        if (overriddenComponentEnabled.isEmpty()) {
            overriddenComponentEnabled.addAll(keep)
            return
        }
        for (key in overriddenComponentEnabled.filter { it !in keep }.toList()) {
            overriddenComponentEnabled.remove(key)
            if (!key.node.isRemoved && !key.node.scene.isClosed && key.node.component(key.id) != null) {
                key.node.setComponentEnabled(key.id, key.node.persistedComponentEnabled(key.id), persist = false)
            }
        }
        overriddenComponentEnabled.addAll(keep)
    }

    private fun restoreModifiedComponents(keep: Set<ComponentKey>) {
        if (modifiedComponents.isEmpty()) {
            modifiedComponents.addAll(keep)
            return
        }
        for (key in modifiedComponents.filter { it !in keep }.toList()) {
            modifiedComponents.remove(key)
            if (!key.node.isRemoved && !key.node.scene.isClosed) {
                key.node.persistedComponent(key.id)?.let { saved ->
                    if (key.node.component(key.id)?.let { it::class == saved::class } == true) {
                        key.node.setComponent(key.id, saved, persist = false)
                    }
                }
            }
        }
        modifiedComponents.addAll(keep)
    }

    private fun detachStaleComponents(keep: Set<ComponentKey>) {
        if (attachedComponents.isEmpty()) return
        for (key in attachedComponents.keys.filter { it !in keep }) {
            val entry = attachedComponents.remove(key) ?: continue
            if (!entry.node.isRemoved && !entry.node.scene.isClosed) {
                entry.node.detach(entry.id)
            }
        }
    }

    private fun removeStaleNodes(keep: Set<UUID>) {
        if (spawnedNodes.isEmpty()) return
        for (id in spawnedNodes.keys.filter { it !in keep }.asReversed()) {
            val entry = spawnedNodes.remove(id) ?: continue
            if (!entry.node.isRemoved && !entry.node.scene.isClosed) {
                entry.node.remove()
            }
        }
    }

    private fun resolveNode(
        root: SceneObject,
        target: PoseTarget?,
        address: SceneAddress?,
        boneName: String?,
        createdByName: Map<String, SceneObject>,
    ): SceneObject? {
        if (address != null) {
            return resolveAddressNode(root, address)
        }
        if (boneName == null) return root
        createdByName[boneName]?.takeUnless { it.isRemoved }?.let { return it }
        return resolvePersistentNode(root, target, address = null, boneName = boneName)
    }

    private fun resolvePersistentNode(
        root: SceneObject,
        target: PoseTarget?,
        address: SceneAddress?,
        boneName: String?,
    ): SceneObject? {
        if (address != null) return resolveAddressNode(root, address)
        if (boneName == null) return root
        target?.node(boneName)?.takeUnless { it.isRemoved || !it.isPersistent }?.let { return it }
        return findDescendantByName(root, boneName)
    }

    private fun resolveAddressNode(root: SceneObject, address: SceneAddress): SceneObject? {
        val resolved = if (address.instanceId == SceneAddress.SELF) {
            if (address.importedPath.isEmpty()) root else root.resolveRelative(address.importedPath)
        } else {
            root.scene.resolve(address)
        }
        return resolved?.takeUnless { it.isRemoved }
    }

    private fun findDescendantByName(node: SceneObject, name: String): SceneObject? {
        for (child in node.physicalChildren) {
            if (child.isRemoved) continue
            if (!child.isSynthetic && child.isPersistent && child.name == name) return child
            findDescendantByName(child, name)?.let { return it }
        }
        return null
    }

    private fun resolvePersistentComponentId(node: SceneObject, track: MontageTrack): UUID? {
        track.componentId?.let { explicit ->
            return explicit.takeIf { node.isComponentPersistent(it) && node.persistedComponent(it) != null }
        }
        val deterministic = rigComponentId(track.attachment)
        if (node.isComponentPersistent(deterministic) && node.persistedComponent(deterministic) != null) {
            return deterministic
        }
        for ((id, value) in node.persistedComponents()) {
            if (safeRigId(value) == track.attachment) return id
        }
        return null
    }

    private fun dropClearedReferences() {
        spawnedNodes.clear()
        spawnedNodeByPath.clear()
        attachedComponents.clear()
        modifiedComponents.clear()
        overriddenComponentEnabled.clear()
        overriddenNodeEnabled.clear()
        overriddenNodePoses.clear()
        overriddenModelVisibility.clear()
    }

    private fun orderCreatedNodes(origins: Map<String, RigBoneOrigin>): List<Pair<String, RigBoneOrigin>> {
        val remaining = origins.toMutableMap()
        val ordered = ArrayList<Pair<String, RigBoneOrigin>>(origins.size)
        while (remaining.isNotEmpty()) {
            val ready = remaining.filterValues { origin ->
                val parent = origin.parent
                parent == null || parent !in remaining
            }
            if (ready.isEmpty()) {
                for ((name, origin) in remaining) ordered += name to origin
                break
            }
            for ((name, origin) in ready) {
                ordered += name to origin
                remaining.remove(name)
            }
        }
        return ordered
    }

    private fun windowedSpec(attachment: MontageAttachment, time: Float): Any? {
        val window = attachment.windows.firstOrNull { it.contains(time) }
        return when (val spec = attachment.spec) {
            is Sound -> {
                if (window == null) spec.copy(playing = false, clock = null)
                else spec.copy(playing = true, clock = time - window.start)
            }

            is VfxComponent -> {
                if (window == null) spec.copy(emitting = false) else spec
            }

            else -> spec.takeIf { window != null }
        }
    }

    private fun MontageTrack.matchesAttachment(attachment: MontageAttachment): Boolean {
        if (this.attachment != attachment.spec.rigId) return false
        return if (target != null && attachment.target != null) {
            target == attachment.target
        } else {
            target == null && attachment.target == null && bone == attachment.bone
        }
    }

    private fun driveTracks(spec: Any, tracks: List<MontageTrack>, time: Float, weight: Float): Any =
        tracks.fold(spec) { current, track ->
            RigFields.drive(current, track.property, time, track, weight) ?: current
        }

    private fun safeRigId(spec: Any): String? = if (spec is UnknownRigComponent) spec.id
    else RigAttachmentTypes.of(spec)?.instanceId(spec)

    private fun legacyNodeId(key: String): UUID = UUID.nameUUIDFromBytes(key.toByteArray(StandardCharsets.UTF_8))
}
