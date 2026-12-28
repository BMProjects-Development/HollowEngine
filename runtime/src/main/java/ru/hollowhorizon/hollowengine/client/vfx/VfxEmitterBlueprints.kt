package ru.hollowhorizon.hollowengine.client.vfx

import org.joml.Matrix4f
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDrawList
import ru.hollowhorizon.hollowengine.common.events.factory.EventSubscription
import ru.hollowhorizon.hollowengine.common.scene.ComponentChange
import ru.hollowhorizon.hollowengine.common.scene.ComponentHierarchy
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneChangedEvent
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.vfx.VfxEmitterSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeSpec
import java.util.*

/**
 * Reconciles and drives child-template [VfxBehaviorComponent] blueprints under one owning [VfxEmitter]
 * without activating the template [SceneObject]s themselves.
 */
internal class VfxEmitterBlueprints {
    private data class BlueprintKey(val node: SceneObject, val bindingId: UUID)
    private data class FoundSpec(val node: SceneObject, val bindingId: UUID, val spec: VfxNodeSpec)

    private val entries = LinkedHashMap<BlueprintKey, VfxBehaviorComponent<*>>()
    private val changes = mutableMapOf<BlueprintKey, MutableSet<SchemaPath>>()

    var behaviors: List<VfxBehaviorComponent<*>> = emptyList()
        private set

    var emitters: List<VfxEmitter> = emptyList()
        private set

    private var watchedScene: Scene? = null
    private var sceneSubscription: EventSubscription? = null
    private var dirty = true

    fun markDirty() {
        dirty = true
    }

    internal var meshes = emptyList<ParticleBranch>()
        private set

    val hasDraws: Boolean get() = meshes.any { it.visible } || behaviors.any { it.hasDraws }

    val readsLight: Boolean get() = needsParticleLight || emitters.any { it.isNodeActive && it.readsLight }

    /** Nested emitters sample their own particles in their own simulation space. */
    val needsParticleLight: Boolean get() = meshes.any { it.visible } ||
        behaviors.any { it !is VfxEmitter && it.isNodeActive && it.readsLight }

    val isIdle: Boolean get() = behaviors.all { !it.isNodeActive || it.isIdle }

    val isFinished: Boolean get() = emitters.all { !it.isNodeActive || it.isFinished }

    private fun watch(root: SceneObject) {
        val scene = root.scene
        if (watchedScene === scene) return
        unwatch()
        watchedScene = scene
        sceneSubscription = scene.onChanged.register { event ->
            if (event is SceneChangedEvent.Transform) return@register
            if (event is SceneChangedEvent.Component && event.change is ComponentChange.Properties) {
                val node = event.owner as? SceneObject ?: return@register
                if (node.component(event.id) !is VfxNodeSpec) return@register
                val key = BlueprintKey(node, event.id)
                if (key in entries) changes.getOrPut(key) { linkedSetOf() }.addAll(event.change.paths)
                return@register
            }
            if (dirty) return@register
            if (event !is SceneChangedEvent.Hierarchy) {
                val node = event.owner as? SceneObject ?: return@register
                if (!node.isInBranch(root)) return@register
            }
            dirty = true
        }
    }

    private fun unwatch() {
        sceneSubscription?.close()
        sceneSubscription = null
        watchedScene = null
    }

    /** Returns true when particle channels may need sampling before the next simulation step. */
    fun sync(emitter: VfxEmitter, host: SceneVfxEffects): Boolean {
        val owner = emitter.owner
        watch(owner)
        if (!dirty) {
            if (changes.isEmpty()) return false
            for ((key, paths) in changes) entries[key]?.onSpecChanged(paths)
            changes.clear()
            return true
        }
        dirty = false

        val found = ArrayList<FoundSpec>()
        collectSpecs(owner, found)

        val seen = HashSet<BlueprintKey>(found.size)
        val nextBehaviors = ArrayList<VfxBehaviorComponent<*>>(found.size)
        val nextEmitters = ArrayList<VfxEmitter>()
        var topologyChanged = false

        for (item in found) {
            val key = BlueprintKey(item.node, item.bindingId)
            seen.add(key)
            val childEnabled = isEnabledUpTo(item.node, owner) && item.node.componentEnabled(item.bindingId) &&
                ComponentHierarchy.permitsActivation(item.node, item.spec)
            val existing = entries[key]
            val behavior = if (existing != null && existing.spec === item.spec) {
                if (childEnabled) {
                    changes[key]?.let(existing::onSpecChanged)
                    existing.resumeBlueprint(host, emitter)
                } else existing.suspendBlueprint()
                existing
            } else {
                if (existing != null) {
                    existing.removeBlueprint()
                    topologyChanged = true
                }
                val created = ClientVfxBridge.createBehavior(
                    item.node,
                    item.bindingId,
                    item.spec,
                ) ?: continue
                entries[key] = created
                topologyChanged = true
                if (childEnabled) {
                    created.activateBlueprint(host, emitter, childSeed(emitter.seed, item.node, nextBehaviors.size))
                }
                created
            }

            nextBehaviors += behavior
            if (behavior is VfxEmitter) {
                behavior.syncChildren()
                nextEmitters += behavior
            }
        }

        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key !in seen) {
                entry.value.removeBlueprint()
                iterator.remove()
                topologyChanged = true
            }
        }

        changes.clear()
        if (behaviors != nextBehaviors) topologyChanged = true
        val nextMeshes = ParticleBranch.collect(emitter, nextBehaviors)
        if (meshes.isEmpty() != nextMeshes.isEmpty()) topologyChanged = true
        meshes = nextMeshes
        behaviors = nextBehaviors
        emitters = nextEmitters
        if (topologyChanged) host.markTopologyDirty()
        return true
    }

    fun invalidateBindings() {
        behaviors.forEach {
            it.invalidateBinding()
            it.ensureBound()
        }
    }

    fun placeAll(host: SceneVfxEffects) {
        for (behavior in behaviors) {
            behavior.place()
            behavior.fillContext(host)
        }
    }

    fun updateAll(dt: Float) {
        for (behavior in behaviors) {
            if (behavior.isNodeActive) behavior.update(dt)
        }
    }

    fun frameAll() {
        for (behavior in behaviors) {
            if (behavior.isNodeActive) behavior.frame()
        }
    }

    fun collectDraws(into: VfxDrawList, placement: Matrix4f, host: SceneVfxEffects) {
        for (behavior in behaviors) {
            if (!behavior.isNodeActive) continue
            behavior.fillContext(host)
            behavior.collect(into, placement)
        }
    }

    fun submitToBucket(frame: RenderFrame, sceneToView: Matrix4fc) {
        for (mesh in meshes) mesh.submit(frame, sceneToView)
        for (behavior in behaviors) {
            if (behavior is VfxEmitter) {
                behavior.submitBlueprintDraws(frame, sceneToView)
            } else if (behavior.hasDraws) {
                behavior.ensureBound()
                behavior.submitToBucket(frame, sceneToView)
            }
        }
    }

    fun holdAll() = emitters.forEach(VfxEmitter::hold)

    fun releaseAll() = emitters.forEach(VfxEmitter::release)

    fun stopAll(immediate: Boolean) = behaviors.forEach { it.stop(immediate) }

    fun pauseAll() = behaviors.forEach(VfxBehaviorComponent<*>::pause)

    fun restartAll() = behaviors.forEach(VfxBehaviorComponent<*>::restart)

    fun suspendAll() = behaviors.forEach(VfxBehaviorComponent<*>::suspendBlueprint)

    fun removeAll() {
        unwatch()
        behaviors.forEach(VfxBehaviorComponent<*>::removeBlueprint)
        entries.clear()
        changes.clear()
        meshes = emptyList()
        behaviors = emptyList()
        emitters = emptyList()
        dirty = true
    }

    fun rebindSeeds(parentSeed: Int) {
        behaviors.forEachIndexed { index, behavior ->
            behavior.rebindWithSeed(childSeed(parentSeed, behavior.owner, index))
        }
    }

    fun collectEmitters(out: MutableList<VfxEmitter>) {
        for (child in emitters) {
            out += child
            child.collectEmitters(out)
        }
    }

    fun find(node: SceneObject): VfxBehaviorComponent<*>? {
        behaviors.firstOrNull { it.owner === node }?.let { return it }
        for (child in emitters) {
            child.findBlueprint(node)?.let { return it }
        }
        return null
    }

    private fun collectSpecs(parent: SceneObject, out: MutableList<FoundSpec>) {
        for (child in parent.physicalChildren) {
            if (child.isRemoved) continue
            var childIsEmitter = false
            for ((id, component) in child.components) {
                val spec = component as? VfxNodeSpec ?: continue
                out += FoundSpec(child, id, spec)
                if (spec is VfxEmitterSpec) childIsEmitter = true
            }
            if (!childIsEmitter) collectSpecs(child, out)
        }
    }

    private fun childSeed(parentSeed: Int, node: SceneObject, order: Int): Int =
        parentSeed + (order + 1) * 7919 + node.name.hashCode()
}
