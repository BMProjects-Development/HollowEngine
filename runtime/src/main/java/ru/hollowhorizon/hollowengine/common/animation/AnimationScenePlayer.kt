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
    private val modifiedEnabled = LinkedHashSet<ComponentKey>()
    private val modifiedNodeEnabled = LinkedHashSet<SceneObject>()

    val isActive: Boolean
        get() = spawnedNodes.isNotEmpty() || attachedComponents.isNotEmpty() ||
            modifiedComponents.isNotEmpty() || modifiedEnabled.isNotEmpty() || modifiedNodeEnabled.isNotEmpty()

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
        val frameModifiedEnabled = LinkedHashSet<ComponentKey>()
        val frameNodeEnabled = LinkedHashSet<SceneObject>()
        val createdByPath = HashMap<List<ScenePathSegment>, SceneObject>()

        applySceneOps(
            root = root,
            moments = moments,
            createdByPath = createdByPath,
            frameSpawned = frameSpawned,
            frameAttached = frameAttached,
            frameModified = frameModified,
            frameModifiedEnabled = frameModifiedEnabled,
            frameNodeEnabled = frameNodeEnabled,
        )
        applyDrivenTracks(root, target, moments, createdByPath, frameAttached, frameModified, frameModifiedEnabled)
        applyNodeEnabled(root, target, moments, createdByPath, frameNodeEnabled)

        finishDrivenComponents(frameModified)
        finishDrivenEnabled(frameModifiedEnabled)
        finishDrivenNodeEnabled(frameNodeEnabled)
        detachStaleComponents(frameAttached)
        removeStaleNodes(frameSpawned)
    }

    fun clear() {
        finishDrivenComponents(emptySet())
        finishDrivenEnabled(emptySet())
        finishDrivenNodeEnabled(emptySet())
        detachStaleComponents(emptySet())
        removeStaleNodes(emptySet())
    }

    private fun applySceneOps(
        root: SceneObject,
        moments: List<AnimationMoment>,
        createdByPath: MutableMap<List<ScenePathSegment>, SceneObject>,
        frameSpawned: MutableSet<UUID>,
        frameAttached: MutableSet<ComponentKey>,
        frameModified: MutableSet<ComponentKey>,
        frameModifiedEnabled: MutableSet<ComponentKey>,
        frameNodeEnabled: MutableSet<SceneObject>,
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
                        node.enabled = op.enabled
                        if (node.isPersistent) frameNodeEnabled += node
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
                                node.setComponent(op.id, value.data, persist = false)
                                node.setComponentEnabled(op.id, value.enabled, persist = false)
                                if (key in attachedComponents) frameAttached += key
                            }
                        } else if (existing::class == value.data::class) {
                            node.componentSet.evaluate(op.id, this, value.data)
                            node.componentSet.evaluateEnabled(op.id, this, value.enabled)
                            frameModified += key
                            frameModifiedEnabled += key
                        }
                    }

                    is PrefabOp.RemoveComponent -> {
                        val node = resolveOpNode(root, scope + op.path, createdByPath) ?: continue
                        val key = ComponentKey(node, op.id)
                        attachedComponents.remove(key)
                        if (node.component(op.id) != null) {
                            if (node.isComponentPersistent(op.id)) {
                                node.componentSet.evaluateEnabled(op.id, this, false)
                                frameModifiedEnabled += key
                            } else {
                                node.detach(op.id)
                            }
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
        moments: List<AnimationMoment>,
        createdByPath: Map<List<ScenePathSegment>, SceneObject>,
        frameAttached: Set<ComponentKey>,
        frameModified: MutableSet<ComponentKey>,
        frameModifiedEnabled: MutableSet<ComponentKey>,
    ) {
        if (moments.none { it.animation.properties.isNotEmpty() }) return
        val nextValues = LinkedHashMap<ComponentKey, Any>()
        val nextEnabled = LinkedHashMap<ComponentKey, Boolean>()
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
                if (track.property == ComponentFields.ENABLED_PROPERTY) {
                    val baseEnabled = nextEnabled[key] ?: if (key in frameAttached || key in frameModifiedEnabled) {
                        key.node.componentEnabled(key.id)
                    } else {
                        key.node.componentSet.inputEnabled(key.id)
                    }
                    nextEnabled[key] = ComponentFields.evaluateEnabled(track, moment.time, baseEnabled)
                } else {
                    grouped.getOrPut(key) { ArrayList() }.add(track)
                }
            }
            for ((key, tracks) in grouped) {
                val base = nextValues[key] ?: if (key in frameAttached || key in frameModified) {
                    key.node.component(key.id)
                } else {
                    key.node.componentSet.animationInput(key.id)
                } ?: continue
                nextValues[key] = ComponentFields.driveAll(base, tracks, moment.time, moment.weight)
            }
        }
        for ((key, value) in nextValues) {
            if (!key.node.isRemoved && !key.node.scene.isClosed) {
                if (key in frameAttached) key.node.setComponent(key.id, value, persist = false)
                else {
                    key.node.componentSet.evaluate(key.id, this, value)
                    frameModified += key
                }
            }
        }
        for ((key, enabled) in nextEnabled) {
            if (!key.node.isRemoved && !key.node.scene.isClosed && key.node.component(key.id) != null) {
                if (key in frameAttached) key.node.setComponentEnabled(key.id, enabled, persist = false)
                else {
                    key.node.componentSet.evaluateEnabled(key.id, this, enabled)
                    frameModifiedEnabled += key
                }
            }
        }
    }

    private fun applyNodeEnabled(
        root: SceneObject,
        target: PoseTarget?,
        moments: List<AnimationMoment>,
        createdByPath: Map<List<ScenePathSegment>, SceneObject>,
        frameNodeEnabled: MutableSet<SceneObject>,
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
            node.enabled = enabled
            if (node.isPersistent) frameNodeEnabled += node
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
        return createdByPath[path]?.takeUnless { it.isRemoved } ?: root.resolveRelative(path)
            ?.takeUnless { it.isRemoved }
    }

    private fun finishDrivenComponents(keep: Set<ComponentKey>) {
        if (modifiedComponents.isNotEmpty()) {
            for (key in modifiedComponents.filter { it !in keep }) {
                modifiedComponents.remove(key)
                if (!key.node.isRemoved && !key.node.scene.isClosed && key.node.isComponentPersistent(key.id)) {
                    key.node.componentSet.evaluate(key.id, this, null)
                }
            }
        }
        modifiedComponents.addAll(keep)
    }

    private fun finishDrivenEnabled(keep: Set<ComponentKey>) {
        if (modifiedEnabled.isNotEmpty()) {
            for (key in modifiedEnabled.filter { it !in keep }) {
                modifiedEnabled.remove(key)
                if (!key.node.isRemoved && !key.node.scene.isClosed && key.node.isComponentPersistent(key.id)) {
                    key.node.componentSet.evaluateEnabled(key.id, this, null)
                }
            }
        }
        modifiedEnabled.addAll(keep)
    }

    private fun finishDrivenNodeEnabled(keep: Set<SceneObject>) {
        if (modifiedNodeEnabled.isNotEmpty()) {
            for (node in modifiedNodeEnabled.filter { it !in keep }) {
                modifiedNodeEnabled.remove(node)
                if (!node.isRemoved && !node.scene.isClosed) {
                    node.enabled = node.persistedEnabled
                }
            }
        }
        modifiedNodeEnabled.addAll(keep)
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
        modifiedEnabled.clear()
        modifiedNodeEnabled.clear()
    }
}
