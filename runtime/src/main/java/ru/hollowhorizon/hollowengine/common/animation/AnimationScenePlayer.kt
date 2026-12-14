package ru.hollowhorizon.hollowengine.common.animation

import ru.hollowhorizon.hollowengine.api.schema.ComponentSchema
import ru.hollowhorizon.hollowengine.api.schema.GeneratedAccess
import ru.hollowhorizon.hollowengine.api.schema.schema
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

    private val spawnedNodes = LinkedHashMap<List<String>, SpawnedNode>()
    private val attachedComponents = LinkedHashMap<ComponentKey, ComponentEntry>()
    private var activeRoot: SceneObject? = null
    private var removal: AutoCloseable? = null
    private val poses = Windows<SceneObject>(
        { it.scene.animationRest.poses.retain(it) },
        { it.scene.animationRest.poses.release(it) },
    )
    private val switches = Windows<SceneObject>(
        { it.scene.animationRest.switches.retain(it) },
        { it.scene.animationRest.switches.release(it) },
    )
    private val fields = Windows<AnimationRestState.Field>(
        { it.entry.owner.scene.animationRest.retain(it) },
        { it.entry.owner.scene.animationRest.release(it) },
    )
    private val enabled = Windows<ComponentEntry>(
        { it.owner.scene.animationRest.components.retain(it) },
        { it.owner.scene.animationRest.components.release(it) },
    )
    private val windows = listOf(poses, switches, fields, enabled)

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
            val spawned = linkedSetOf<List<String>>()
            val attached = linkedSetOf<ComponentKey>()
            val failures = SceneFailures()

            val paths = HashMap<List<String>, SceneObject>()
            applySceneOps(root, moments, paths, spawned, attached)
            poses.endFrame(failures)
            applyTracks(root, target, moments, paths, attached)
            fields.endFrame(failures)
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

    private class Windows<T>(private val enter: (T) -> Unit, private val exit: (T) -> Unit) {
        private val active = linkedSetOf<T>()
        private val seen = hashSetOf<T>()

        operator fun plusAssign(target: T) {
            visit(target)
        }

        fun visit(target: T): Boolean {
            if (active.add(target)) enter(target)
            return seen.add(target)
        }

        fun seen(target: T) = target in seen

        fun endFrame(failures: SceneFailures) {
            val iterator = active.iterator()
            while (iterator.hasNext()) {
                val target = iterator.next()
                if (target in seen) continue
                iterator.remove()
                failures.capture { exit(target) }
            }
            seen.clear()
        }

        fun clear(failures: SceneFailures) {
            seen.clear()
            endFrame(failures)
        }
    }

    private fun owns(entry: ComponentEntry) =
        attachedComponents.isNotEmpty() && attachedComponents[ComponentKey(entry.owner as SceneObject, entry.id)] === entry

    private fun setEnabled(entry: ComponentEntry, value: Boolean) {
        if (!owns(entry)) enabled += entry
        entry.store.setEnabled(entry.id, value, replicate = false)
    }

    private fun applySceneOps(
        root: SceneObject,
        moments: List<AnimationMoment>,
        createdByPath: MutableMap<List<String>, SceneObject>,
        frameSpawned: MutableSet<List<String>>,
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
                        val fullPath = fullParent + op.name
                        val parent = resolveOpNode(root, fullParent, createdByPath) ?: continue
                        val source = op.source?.let(::SceneSource)
                        if (source != null && parent.hasSourceCycle(source)) continue
                        val pose = op.pose?.let(SceneTransformSerializer::readPose)
                        val node = ensureSpawnedNode(
                            parent = parent,
                            key = fullPath,
                            preferredName = op.name,
                            source = source,
                            pose = pose,
                            enabled = op.enabled,
                            frameSpawned = frameSpawned,
                        ) ?: continue
                        createdByPath[fullPath] = node
                    }

                    is PrefabOp.SetPose -> {
                        val node = resolveOpNode(root, scope + op.path, createdByPath) ?: continue
                        val pose = SceneTransformSerializer.readPose(op.pose) ?: continue
                        poses += node
                        SceneConstraintSolver.setUnconstrainedPose(node, pose)
                    }

                    is PrefabOp.SetEnabled -> {
                        val node = resolveOpNode(root, scope + op.path, createdByPath) ?: continue
                        switches += node
                        node.enabled = op.enabled
                    }

                    is PrefabOp.SetComponent -> {
                        val node = resolveOpNode(root, scope + op.path, createdByPath) ?: continue
                        val value = SceneComponentData.readPrefabResolvingSelf(op.component, scopedRoot) ?: continue
                        if (!ComponentRules.of(value.data.javaClass).acceptsOwner(node)) continue
                        val key = ComponentKey(node, op.id)
                        var entry = node.componentSet.entry(op.id)
                        if (entry == null) {
                            node.attachLocal(value.data, op.id, value.enabled)
                            entry = node.componentSet.entry(op.id) ?: continue
                            attachedComponents[key] = entry
                            node.scene.animationRest.attached.add(entry)
                        }
                        if (entry.type != ComponentRegistry.canonicalType(value.data::class)) continue
                        if (attachedComponents[key] === entry) frameAttached += key
                        else if (entry.data is Component) {
                            for (field in (entry.data as Component).schema().configuration) {
                                fields += AnimationRestState.Field(entry, field.index)
                            }
                        }
                        if (entry.data !== value.data) entry.store.set(entry.id, value.data, replicate = false)
                        setEnabled(entry, value.enabled)
                    }

                    is PrefabOp.RemoveComponent -> {
                        val node = resolveOpNode(root, scope + op.path, createdByPath) ?: continue
                        val entry = node.componentSet.entry(op.id) ?: continue
                        if (!owns(entry)) setEnabled(entry, false)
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
        createdByPath: Map<List<String>, SceneObject>,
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
                if (owns(entry) && ComponentKey(targetNode, componentId) !in frameAttached) continue
                if (track.property == ComponentFields.ENABLED_PROPERTY) {
                    setEnabled(entry, ComponentFields.evaluateEnabled(track, moment.time, entry.enabled))
                } else {
                    grouped.getOrPut(entry) { ArrayList() }.add(track)
                }
            }
            for ((entry, tracks) in grouped) {
                val input = entry.data
                val schema = if (!owns(entry) && input is GeneratedAccess) ComponentSchema.of(input) else null
                var result = input
                for (track in tracks) {
                    result = ComponentFields.applyTrack(result, track.property, moment.time, track, moment.weight) { name ->
                        val index = schema?.get(name.substringBefore('.'))?.index ?: return@applyTrack null
                        val field = AnimationRestState.Field(entry, index, name.substringAfter('.', ""))
                        if (!fields.visit(field) || moment.weight >= 1f) return@applyTrack null
                        if (field.path.isNotEmpty() && fields.seen(field.copy(path = ""))) return@applyTrack null
                        entry.owner.scene.animationRest.initial(field)
                    } ?: result
                }
                if (result !== input) entry.store.set(entry.id, result, replicate = false)
            }
        }
    }

    private fun applySwitches(
        root: SceneObject,
        target: PoseTarget?,
        moments: List<AnimationMoment>,
        createdByPath: Map<List<String>, SceneObject>,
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
        key: List<String>,
        preferredName: String,
        source: SceneSource?,
        pose: TrsTransformF?,
        enabled: Boolean?,
        frameSpawned: MutableSet<List<String>>,
    ): SceneObject? {
        if (parent.isRemoved || parent.scene.isClosed) return null
        val existing = spawnedNodes[key]
        val node = if (existing != null && !existing.node.isRemoved && existing.parent === parent) {
            existing.node
        } else {
            if (existing != null && !existing.node.isRemoved && !existing.node.scene.isClosed) {
                existing.node.scene.animationRest.spawned.remove(existing.node)
                existing.node.remove()
            }
            val uniqueName = parent.uniqueChildName(preferredName)
            parent.importChild(uniqueName).also {
                it.scene.animationRest.spawned.add(it)
                spawnedNodes[key] = SpawnedNode(it, parent)
            }
        }
        frameSpawned += key
        if (pose != null && !node.localTransform.hasSamePoseAs(pose)) {
            node.localTransform.set(pose)
        }
        if (enabled != null) node.enabled = enabled
        if (node.sceneSource != source) {
            node.setDefaultSceneSource(source, null)
        }
        return node
    }

    private fun resolveOpNode(
        root: SceneObject,
        path: List<String>,
        createdByPath: Map<List<String>, SceneObject>,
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
            key.node.scene.animationRest.attached.remove(entry)
            if (!key.node.isRemoved && !key.node.scene.isClosed && entry.store.contains(entry)) {
                failures.capture { key.node.detachInternal(key.id, recordDefaultRemoval = false) }
            }
        }
    }

    private fun removeStaleNodes(keep: Set<List<String>>, failures: SceneFailures) {
        for (key in spawnedNodes.keys.filter { it !in keep }.asReversed()) {
            val entry = spawnedNodes.remove(key) ?: continue
            entry.node.scene.animationRest.spawned.remove(entry.node)
            if (!entry.node.isRemoved && !entry.node.scene.isClosed) failures.capture { entry.node.remove() }
        }
    }

    private fun resolveTrackNode(
        root: SceneObject,
        scopedRoot: SceneObject,
        target: PoseTarget?,
        scope: List<String>,
        track: PropertyAnimationTrack,
        createdByPath: Map<List<String>, SceneObject>,
    ): SceneObject? {
        val address = track.target ?: return resolveOpNode(root, scope, createdByPath)
        if (address.relative && !address.isExternal) {
            return resolveOpNode(root, scope + address.path, createdByPath)
        }
        return scopedRoot.resolveAddress(address)?.takeUnless { it.isRemoved }
    }

    private fun resolveNodeTrack(
        root: SceneObject,
        scopedRoot: SceneObject,
        target: PoseTarget?,
        scope: List<String>,
        track: NodeAnimationTrack,
        createdByPath: Map<List<String>, SceneObject>,
    ): SceneObject? {
        val address = track.target
        if (address != null) {
            return if (address.relative && !address.isExternal) {
                resolveOpNode(root, scope + address.path, createdByPath)
            } else {
                scopedRoot.resolveAddress(address)?.takeUnless { it.isRemoved }
            }
        }
        if (track.node.isBlank()) return scopedRoot
        target?.node(track.node)?.takeUnless { it.isRemoved }?.let { return it }
        return findDescendantByName(scopedRoot, track.node)
    }

    private fun findDescendantByName(node: SceneObject, name: String): SceneObject? {
        for (child in node.physicalChildren) {
            if (child.isRemoved) continue
            if (!child.isSynthetic && child.name == name) return child
            findDescendantByName(child, name)?.let { return it }
        }
        return null
    }

}
