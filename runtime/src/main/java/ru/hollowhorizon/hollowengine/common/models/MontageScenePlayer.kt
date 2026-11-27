package ru.hollowhorizon.hollowengine.common.models

import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import java.util.*
import kotlin.reflect.KClass

/**
 * Plays active [MontageMoment] actions directly onto a live [SceneObject] subtree using the
 * standard scene API (`create(..., persistent = false)`, `setSceneSource(...)`,
 * `attach(..., persistent = false)`, `setComponent(..., persist = false)`, `setEnabled(..., persist = false)`,
 * `setLocalTransform(..., persist = false)`).
 */
internal class MontageScenePlayer {
    private data class SpawnedNode(val node: SceneObject, val parent: SceneObject)

    private data class AttachedComponent(val node: SceneObject, val id: UUID, val type: KClass<*>)

    private data class ComponentKey(val node: SceneObject, val id: UUID)

    private val spawnedNodes = LinkedHashMap<UUID, SpawnedNode>()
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
        val createdByPath = HashMap<List<ScenePathSegment>, SceneObject>()

        applySceneOps(
            root = root,
            moments = moments,
            createdByPath = createdByPath,
            frameSpawned = frameSpawned,
            frameAttached = frameAttached,
            frameModified = frameModified,
            frameComponentEnabled = frameComponentEnabled,
            frameNodeEnabled = frameNodeEnabled,
            frameNodePoses = frameNodePoses,
        )
        applyDrivenTracks(root, target, moments, createdByPath, frameAttached, frameModified)
        val frameModelVis = applyBoneVisibility(root, target, moments, frameNodeEnabled)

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
    }

    private fun applySceneOps(
        root: SceneObject,
        moments: List<MontageMoment>,
        createdByPath: MutableMap<List<ScenePathSegment>, SceneObject>,
        frameSpawned: MutableSet<UUID>,
        frameAttached: MutableSet<ComponentKey>,
        frameModified: MutableSet<ComponentKey>,
        frameComponentEnabled: MutableSet<ComponentKey>,
        frameNodeEnabled: MutableSet<SceneObject>,
        frameNodePoses: MutableSet<SceneObject>,
    ) {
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

                    is PrefabOp.SetSource -> Unit
                }
            }
        }
    }

    private fun applyDrivenTracks(
        root: SceneObject,
        target: PoseTarget?,
        moments: List<MontageMoment>,
        createdByPath: Map<List<ScenePathSegment>, SceneObject>,
        frameAttached: Set<ComponentKey>,
        frameModified: MutableSet<ComponentKey>,
    ) {
        val nextValues = LinkedHashMap<ComponentKey, Any>()
        for (moment in moments) {
            val grouped = LinkedHashMap<ComponentKey, MutableList<MontageTrack>>()
            for (track in moment.montage.tracks) {
                val componentId = track.componentId ?: continue
                val targetNode = resolveTrackNode(root, target, track, createdByPath) ?: continue
                if (targetNode.isRemoved) continue
                val key = ComponentKey(targetNode, componentId)
                if (key !in frameAttached && !targetNode.isComponentPersistent(componentId)) continue
                grouped.getOrPut(key) { ArrayList() }.add(track)
            }
            for ((key, tracks) in grouped) {
                val overwrittenThisFrame = key in frameAttached || key in frameModified
                val base = nextValues[key] ?: if (overwrittenThisFrame) {
                    key.node.component(key.id)
                } else {
                    key.node.persistedComponent(key.id)
                } ?: continue
                nextValues[key] = driveTracks(base, tracks, moment.time, moment.weight)
            }
        }
        for ((key, value) in nextValues) {
            if (!key.node.isRemoved && !key.node.scene.isClosed) {
                key.node.setComponent(key.id, value, persist = false)
                if (key !in frameAttached) frameModified += key
            }
        }
    }

    private fun applyBoneVisibility(
        root: SceneObject,
        target: PoseTarget?,
        moments: List<MontageMoment>,
        frameNodeEnabled: MutableSet<SceneObject>,
    ): Set<SceneObject> {
        val keyedModels = LinkedHashMap<SceneObject, Boolean>()
        val keyedNodes = LinkedHashMap<SceneObject, Boolean>()
        for (moment in moments) {
            for (track in moment.montage.bones) {
                if (track.property != MontageBoneProperty.VISIBLE) continue
                val node = resolvePersistentNode(root, target, track.target, track.bone) ?: continue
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

    private fun resolveTrackNode(
        root: SceneObject,
        target: PoseTarget?,
        track: MontageTrack,
        createdByPath: Map<List<ScenePathSegment>, SceneObject>,
    ): SceneObject? {
        track.target?.let { return resolveAddressNode(root, it) }
        return resolveOpNode(root, track.path, createdByPath)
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

    private fun dropClearedReferences() {
        spawnedNodes.clear()
        attachedComponents.clear()
        modifiedComponents.clear()
        overriddenComponentEnabled.clear()
        overriddenNodeEnabled.clear()
        overriddenNodePoses.clear()
        overriddenModelVisibility.clear()
    }

    private fun driveTracks(spec: Any, tracks: List<MontageTrack>, time: Float, weight: Float): Any =
        tracks.fold(spec) { current, track ->
            ComponentFields.drive(current, track.property, time, track, weight) ?: current
        }
}
