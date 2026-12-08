package ru.hollowhorizon.hollowengine.common.animation

import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import java.util.*
import kotlin.reflect.KClass

/**
 * Applies `.anim` scene effects (timed `sceneOps`, `ComponentFields` property tracks, and node enabled state)
 * directly onto a live [SceneObject] subtree.
 */
internal class AnimationScenePlayer {
    private data class SpawnedNode(val node: SceneObject, val parent: SceneObject)

    private data class AttachedComponent(val node: SceneObject, val id: UUID, val type: KClass<*>)

    private data class ComponentKey(val node: SceneObject, val id: UUID)

    private val spawnedNodes = LinkedHashMap<UUID, SpawnedNode>()
    private val attachedComponents = LinkedHashMap<ComponentKey, AttachedComponent>()
    private val modifiedComponents = LinkedHashSet<ComponentKey>()

    val isActive: Boolean
        get() = spawnedNodes.isNotEmpty() || attachedComponents.isNotEmpty() || modifiedComponents.isNotEmpty()

    fun apply(root: SceneObject, target: PoseTarget?, moments: List<AnimationMoment>) {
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
        val createdByPath = HashMap<List<ScenePathSegment>, SceneObject>()

        applySceneOps(
            root = root,
            moments = moments,
            createdByPath = createdByPath,
            frameSpawned = frameSpawned,
            frameAttached = frameAttached,
        )
        applyDrivenTracks(root, target, moments, createdByPath, frameAttached, frameModified)
        applyNodeEnabled(root, target, moments, createdByPath)

        finishDrivenComponents(frameModified)
        detachStaleComponents(frameAttached)
        removeStaleNodes(frameSpawned)
    }

    fun clear() {
        finishDrivenComponents(emptySet())
        detachStaleComponents(emptySet())
        removeStaleNodes(emptySet())
    }

    private fun applySceneOps(
        root: SceneObject,
        moments: List<AnimationMoment>,
        createdByPath: MutableMap<List<ScenePathSegment>, SceneObject>,
        frameSpawned: MutableSet<UUID>,
        frameAttached: MutableSet<ComponentKey>,
    ) {
        for (moment in moments) {
            val scope = moment.scopePath
            val scopedRoot = resolveOpNode(root, scope, createdByPath) ?: continue
            for (sceneOp in moment.animation.sceneOps) {
                if (!sceneOp.isActive(moment.time)) continue
                when (val op = sceneOp.op) {
                    is PrefabOp.AddNode -> {
                        val fullParent = scope + op.parent
                        val parent = resolveOpNode(root, fullParent, createdByPath) ?: continue
                        val source = op.source?.let(::SceneSource)
                        if (source != null && parent.hasSourceCycle(source)) continue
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
                        createdByPath[fullParent + ScenePathSegment(node.name, 1)] = node
                    }

                    is PrefabOp.SetPose -> {
                        val node = resolveOpNode(root, scope + op.path, createdByPath) ?: continue
                        val pose = SceneTreeData.readPose(op.pose) ?: continue
                        if (!node.localTransform.hasSamePoseAs(pose)) node.localTransform.set(pose)
                    }

                    is PrefabOp.SetEnabled -> {
                        val node = resolveOpNode(root, scope + op.path, createdByPath) ?: continue
                        node.setEnabled(op.enabled)
                    }

                    is PrefabOp.SetComponent -> {
                        val node = resolveOpNode(root, scope + op.path, createdByPath) ?: continue
                        val value = PrefabEvaluator.readComponentResolvingSelf(op.component, scopedRoot) ?: continue
                        if (!node.accepts(value.data, persistent = false)) continue
                        val key = ComponentKey(node, op.id)
                        val existing = node.component(op.id)
                        if (existing == null) {
                            node.attach(value.data, op.id, value.enabled, persistent = false)
                            attachedComponents[key] = AttachedComponent(node, op.id, value.data::class)
                            frameAttached += key
                        } else if (!node.isComponentPersistent(op.id)) {
                            if (existing::class == value.data::class) {
                                node.setComponent(op.id, value.data)
                                node.setComponentEnabled(op.id, value.enabled)
                                if (key in attachedComponents) frameAttached += key
                            }
                        } else if (existing::class == value.data::class) {
                            SceneComponentData.put(node, op.id, value)
                        }
                    }

                    is PrefabOp.RemoveComponent -> {
                        val node = resolveOpNode(root, scope + op.path, createdByPath) ?: continue
                        attachedComponents.remove(ComponentKey(node, op.id))
                        node.detach(op.id)
                    }

                    is PrefabOp.SetSource -> Unit
                }
            }
        }
    }

    private fun applyDrivenTracks(
        root: SceneObject,
        target: PoseTarget?,
        moments: List<AnimationMoment>,
        createdByPath: Map<List<ScenePathSegment>, SceneObject>,
        frameAttached: Set<ComponentKey>,
        frameModified: MutableSet<ComponentKey>,
    ) {
        if (moments.none { it.animation.properties.isNotEmpty() }) return
        val nextValues = LinkedHashMap<ComponentKey, Any>()
        for (moment in moments) {
            val scope = moment.scopePath
            val scopedRoot = resolveOpNode(root, scope, createdByPath) ?: continue
            val scopedTarget = if (scope.isEmpty()) target else target?.scopedTo(scopedRoot)
            val grouped = LinkedHashMap<ComponentKey, MutableList<PropertyAnimationTrack>>()
            for (track in moment.animation.properties) {
                val componentId = track.componentId ?: continue
                val targetNode = resolveTrackNode(root, scopedRoot, scopedTarget, scope, track, createdByPath) ?: continue
                if (targetNode.isRemoved) continue
                val key = ComponentKey(targetNode, componentId)
                if (key !in frameAttached && !targetNode.isComponentPersistent(componentId)) continue
                grouped.getOrPut(key) { ArrayList() }.add(track)
            }
            for ((key, tracks) in grouped) {
                val base = nextValues[key] ?: if (key in frameAttached) {
                    key.node.component(key.id)
                } else {
                    key.node.persistedComponent(key.id)
                } ?: continue
                nextValues[key] = ComponentFields.driveAll(base, tracks, moment.time, moment.weight)
            }
        }
        for ((key, value) in nextValues) {
            if (!key.node.isRemoved && !key.node.scene.isClosed) {
                key.node.setComponent(key.id, value, persist = false)
                if (key !in frameAttached) frameModified += key
            }
        }
    }

    private fun applyNodeEnabled(
        root: SceneObject,
        target: PoseTarget?,
        moments: List<AnimationMoment>,
        createdByPath: Map<List<ScenePathSegment>, SceneObject>,
    ) {
        var values: MutableMap<SceneObject, Boolean>? = null
        for (moment in moments) {
            val scope = moment.scopePath
            val scopedRoot = resolveOpNode(root, scope, createdByPath) ?: continue
            val scopedTarget = if (scope.isEmpty()) target else target?.scopedTo(scopedRoot)
            for (track in moment.animation.nodes) {
                if (track.property != NodeTrackProperty.ENABLED) continue
                val node = resolveNodeTrack(root, scopedRoot, scopedTarget, scope, track, createdByPath) ?: continue
                if (node.isRemoved) continue
                val keyedNodes = values ?: LinkedHashMap<SceneObject, Boolean>().also { values = it }
                keyedNodes[node] = track.enabledAt(moment.time)
            }
        }
        for ((node, enabled) in values.orEmpty()) {
            node.setEnabled(enabled)
        }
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
        if (pose != null && !node.localTransform.hasSamePoseAs(pose)) {
            node.localTransform.set(pose)
        }
        if (enabled != null) node.setEnabled(enabled)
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

    private fun finishDrivenComponents(keep: Set<ComponentKey>) {
        if (modifiedComponents.isNotEmpty()) {
            for (key in modifiedComponents.filter { it !in keep }) {
                modifiedComponents.remove(key)
                if (!key.node.isRemoved && !key.node.scene.isClosed && key.node.isComponentPersistent(key.id)) {
                    key.node.component(key.id)?.let { key.node.setComponent(key.id, it, persist = true) }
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
        scopedRoot: SceneObject,
        target: PoseTarget?,
        scope: List<ScenePathSegment>,
        track: PropertyAnimationTrack,
        createdByPath: Map<List<ScenePathSegment>, SceneObject>,
    ): SceneObject? {
        track.target?.let { return resolveAddressNode(scopedRoot, it) }
        return resolveOpNode(root, scope + track.path, createdByPath)
    }

    private fun resolveNodeTrack(
        root: SceneObject,
        scopedRoot: SceneObject,
        target: PoseTarget?,
        scope: List<ScenePathSegment>,
        track: NodeAnimationTrack,
        createdByPath: Map<List<ScenePathSegment>, SceneObject>,
    ): SceneObject? {
        track.target?.let { return resolveAddressNode(scopedRoot, it) }
        if (track.path.isNotEmpty()) return resolveOpNode(root, scope + track.path, createdByPath)
        if (track.node.isBlank()) return scopedRoot
        target?.node(track.node)?.takeUnless { it.isRemoved || !it.isPersistent }?.let { return it }
        return findDescendantByName(scopedRoot, track.node)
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
    }
}
