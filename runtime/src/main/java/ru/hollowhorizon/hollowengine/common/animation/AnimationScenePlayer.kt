package ru.hollowhorizon.hollowengine.common.animation

import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import java.util.*

/**
 * Applies `.anim` scene effects (timed `sceneOps`, `ComponentFields` property tracks, and node enabled state)
 * directly onto a live [SceneObject] subtree.
 */
internal class AnimationScenePlayer {
    private data class SpawnedNode(val node: SceneObject, val parent: SceneObject)

    private data class ComponentKey(val node: SceneObject, val id: UUID)

    private val spawnedNodes = LinkedHashMap<UUID, SpawnedNode>()
    private val attachedComponents = LinkedHashMap<ComponentKey, ComponentEntry>()
    private var activeRoot: SceneObject? = null
    private var removal: AutoCloseable? = null
    private val poses = Windows<SceneObject> { node ->
        if (!node.isRemoved && !node.scene.isClosed) node.localTransform.set(node.persistedTransformOrNull ?: node.baseTransform())
    }
    private val switches = Windows<SceneObject> { node ->
        if (!node.isRemoved && !node.scene.isClosed) node.enabled = node.persistedEnabled
    }
    private val components = Windows<ComponentEntry> { entry ->
        if (entry.attached()) entry.store.set(entry.id, entry.saved, persist = false)
    }
    private val enabled = Windows<ComponentEntry> { entry ->
        if (entry.attached()) entry.store.setEnabled(entry.id, entry.store.persistedComponentEnabled(entry.id), persist = false)
    }
    private val windows = listOf(poses, switches, components, enabled)

    val isActive get() = activeRoot != null

    fun apply(root: SceneObject, target: PoseTarget?, moments: List<AnimationMoment>) {
        if (activeRoot !== root && isActive) clear()
        if (root.isRemoved || root.scene.isClosed || moments.none {
                it.animation.sceneOps.isNotEmpty() || it.animation.properties.isNotEmpty() ||
                    it.animation.nodes.any { node -> node.property == NodeTrackProperty.ENABLED }
            }) {
            if (isActive) clear()
            return
        }
        try {
            val spawned = linkedSetOf<UUID>()
            val attached = linkedSetOf<ComponentKey>()
            val failures = SceneFailures()

            val paths = HashMap<List<ScenePathSegment>, SceneObject>()
            applySceneOps(root, moments, paths, spawned, attached)
            poses.endFrame(failures)
            components.endFrame(failures)
            applyTracks(root, target, moments, paths, attached)
            applySwitches(root, target, moments, paths)
            switches.endFrame(failures)
            enabled.endFrame(failures)
            if (activeRoot == null) {
                activeRoot = root
                removal = root.onRemoval(::clear)
            }
            detachStaleComponents(attached, failures)
            removeStaleNodes(spawned, failures)
            failures.throwIfAny()
        } catch (failure: Exception) {
            runCatching { clear() }.exceptionOrNull()?.let { if (it !== failure) failure.addSuppressed(it) }
            throw failure
        }
    }

    fun clear() {
        val failures = SceneFailures()
        removal?.close()
        removal = null
        activeRoot = null
        windows.forEach { it.clear(failures) }
        detachStaleComponents(emptySet(), failures)
        removeStaleNodes(emptySet(), failures)
        failures.throwIfAny()
    }

    private class Windows<T>(private val exit: (T) -> Unit) {
        private var active = linkedSetOf<T>()
        private var seen = linkedSetOf<T>()

        operator fun plusAssign(target: T) {
            seen.add(target)
        }

        fun endFrame(failures: SceneFailures) {
            val previous = active
            active = seen
            seen = previous
            seen.removeAll(active)
            for (target in seen) failures.capture { exit(target) }
            seen.clear()
        }

        fun clear(failures: SceneFailures) {
            active.addAll(seen)
            seen.clear()
            endFrame(failures)
        }
    }

    private fun ComponentEntry.attached() = !owner.isRemoved && !owner.scene.isClosed && store.contains(this)

    private fun setEnabled(entry: ComponentEntry, value: Boolean) {
        if (entry.persistent) enabled += entry
        entry.store.setEnabled(entry.id, value, persist = false)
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
                        createdByPath[fullParent + ScenePathSegment(op.name, 1)] = node
                    }

                    is PrefabOp.SetPose -> {
                        val node = resolveOpNode(root, scope + op.path, createdByPath) ?: continue
                        val pose = SceneTreeData.readPose(op.pose) ?: continue
                        poses += node
                        node.localTransform.set(pose)
                    }

                    is PrefabOp.SetEnabled -> {
                        val node = resolveOpNode(root, scope + op.path, createdByPath) ?: continue
                        switches += node
                        node.enabled = op.enabled
                    }

                    is PrefabOp.SetComponent -> {
                        val node = resolveOpNode(root, scope + op.path, createdByPath) ?: continue
                        val value = PrefabEvaluator.readComponentResolvingSelf(op.component, scopedRoot) ?: continue
                        if (!node.accepts(value.data, persistent = false)) continue
                        val key = ComponentKey(node, op.id)
                        var entry = node.componentSet.entry(op.id)
                        if (entry == null) {
                            node.attach(value.data, op.id, value.enabled, persistent = false)
                            entry = node.componentSet.entry(op.id) ?: continue
                            attachedComponents[key] = entry
                        }
                        if (entry.type != value.data::class) continue
                        if (!entry.persistent) {
                            if (attachedComponents[key] !== entry) continue
                            frameAttached += key
                        }
                        if (entry.persistent && entry.input !is Component) components += entry
                        if (entry.input !== value.data) node.setComponent(op.id, value.data, persist = false)
                        setEnabled(entry, value.enabled)
                    }

                    is PrefabOp.RemoveComponent -> {
                        val node = resolveOpNode(root, scope + op.path, createdByPath) ?: continue
                        val entry = node.componentSet.entry(op.id) ?: continue
                        if (entry.persistent) setEnabled(entry, false)
                        else frameAttached.remove(ComponentKey(node, op.id))
                    }

                    is PrefabOp.SetSource -> Unit
                }
            }
        }
    }

    private fun applyTracks(
        root: SceneObject,
        target: PoseTarget?,
        moments: List<AnimationMoment>,
        createdByPath: Map<List<ScenePathSegment>, SceneObject>,
        frameAttached: Set<ComponentKey>,
    ) {
        if (moments.none { it.animation.properties.isNotEmpty() }) return
        for (moment in moments) {
            val scope = moment.scopePath
            val scopedRoot = resolveOpNode(root, scope, createdByPath) ?: continue
            val scopedTarget = if (scope.isEmpty()) target else target?.scopedTo(scopedRoot)
            val grouped = LinkedHashMap<ComponentEntry, MutableList<PropertyAnimationTrack>>()
            for (track in moment.animation.properties) {
                val componentId = track.componentId ?: continue
                val targetNode = resolveTrackNode(root, scopedRoot, scopedTarget, scope, track, createdByPath) ?: continue
                if (targetNode.isRemoved) continue
                val entry = targetNode.componentSet.entry(componentId) ?: continue
                if (!entry.persistent && ComponentKey(targetNode, componentId) !in frameAttached) continue
                if (track.property == ComponentFields.ENABLED_PROPERTY) {
                    setEnabled(entry, ComponentFields.evaluateEnabled(track, moment.time, entry.enabled))
                } else {
                    grouped.getOrPut(entry) { ArrayList() }.add(track)
                }
            }
            for ((entry, tracks) in grouped) {
                val input = entry.input
                val result = ComponentFields.applyTracks(input, tracks, moment.time, moment.weight)
                if (result !== input) {
                    entry.store.set(entry.id, result, persist = false)
                }
            }
        }
    }

    private fun applySwitches(
        root: SceneObject,
        target: PoseTarget?,
        moments: List<AnimationMoment>,
        createdByPath: Map<List<ScenePathSegment>, SceneObject>,
    ) {
        for (moment in moments) {
            val scope = moment.scopePath
            val scopedRoot = resolveOpNode(root, scope, createdByPath) ?: continue
            val scopedTarget = if (scope.isEmpty()) target else target?.scopedTo(scopedRoot)
            for (track in moment.animation.nodes) {
                if (track.property != NodeTrackProperty.ENABLED) continue
                val node = resolveNodeTrack(root, scopedRoot, scopedTarget, scope, track, createdByPath) ?: continue
                if (node.isRemoved) continue
                switches += node
                node.enabled = track.enabledAt(moment.time)
            }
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
            val collision = parent.scene.resolve(SceneAddress(id))
            if (collision?.isPersistent == true) return null
            val instanceId = if (collision == null) id else UUID.randomUUID()
            val uniqueName = PrefabOpApplier.uniqueChildName(parent, preferredName, persistent = false)
            parent.create(uniqueName, instanceId, persistent = false).also {
                spawnedNodes[id] = SpawnedNode(it, parent)
            }
        }
        frameSpawned += id
        if (pose != null && !node.localTransform.hasSamePoseAs(pose)) {
            node.localTransform.set(pose)
        }
        if (enabled != null) node.enabled = enabled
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
        if (createdByPath.isEmpty()) return root.resolveRelative(path)?.takeUnless { it.isRemoved }
        for (size in path.size downTo 1) {
            val node = createdByPath[path.subList(0, size)] ?: continue
            if (node.isRemoved) return null
            return if (size == path.size) node else node.resolveRelative(path.drop(size))
        }
        return root.resolveRelative(path)?.takeUnless { it.isRemoved }
    }

    private fun detachStaleComponents(keep: Set<ComponentKey>, failures: SceneFailures) {
        for (key in attachedComponents.keys.filter { it !in keep }) {
            val entry = attachedComponents.remove(key) ?: continue
            if (!key.node.isRemoved && !key.node.scene.isClosed && entry.store.contains(entry)) {
                failures.capture { key.node.detach(key.id) }
            }
        }
    }

    private fun removeStaleNodes(keep: Set<UUID>, failures: SceneFailures) {
        for (id in spawnedNodes.keys.filter { it !in keep }.asReversed()) {
            val entry = spawnedNodes.remove(id) ?: continue
            if (!entry.node.isRemoved && !entry.node.scene.isClosed) failures.capture { entry.node.remove() }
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
        val address = track.target ?: return resolveOpNode(root, scope, createdByPath)
        if (address.instanceId == SceneAddress.SELF && !address.isExternal) {
            return resolveOpNode(root, scope + address.importedPath, createdByPath)
        }
        return resolveAddressNode(scopedRoot, address)
    }

    private fun resolveNodeTrack(
        root: SceneObject,
        scopedRoot: SceneObject,
        target: PoseTarget?,
        scope: List<ScenePathSegment>,
        track: NodeAnimationTrack,
        createdByPath: Map<List<ScenePathSegment>, SceneObject>,
    ): SceneObject? {
        val address = track.target
        if (address != null) {
            return if (address.instanceId == SceneAddress.SELF && !address.isExternal) {
                resolveOpNode(root, scope + address.importedPath, createdByPath)
            } else {
                resolveAddressNode(scopedRoot, address)
            }
        }
        if (track.node.isBlank()) return scopedRoot
        target?.node(track.node)?.takeUnless { it.isRemoved || !it.isPersistent }?.let { return it }
        return findDescendantByName(scopedRoot, track.node)
    }

    private fun resolveAddressNode(root: SceneObject, address: SceneAddress): SceneObject? {
        val local = if (address.isExternal) null else spawnedNodes[address.instanceId]?.node
        val target = if (local == null) address else address.copy(instanceId = checkNotNull(local.createdId))
        return root.resolveAddress(target)?.takeUnless { it.isRemoved }
    }

    private fun findDescendantByName(node: SceneObject, name: String): SceneObject? {
        for (child in node.physicalChildren) {
            if (child.isRemoved) continue
            if (!child.isSynthetic && child.isPersistent && child.name == name) return child
            findDescendantByName(child, name)?.let { return it }
        }
        return null
    }

}
