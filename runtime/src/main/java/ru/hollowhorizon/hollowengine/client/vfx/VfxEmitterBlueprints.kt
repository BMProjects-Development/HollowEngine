package ru.hollowhorizon.hollowengine.client.vfx

import org.joml.Matrix4f
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDrawList
import ru.hollowhorizon.hollowengine.common.events.EventListener
import ru.hollowhorizon.hollowengine.common.events.eventListenerOf
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneChangedEvent
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.createLifecycle
import ru.hollowhorizon.hollowengine.common.vfx.VfxEmitterSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeSpec
import java.util.*

/**
 * Reconciles and drives child-template [VfxBehaviorComponent] blueprints under one owning [VfxEmitter]
 * without activating [ComponentLifecycle] entries on the template [SceneObject]s themselves.
 */
internal class VfxEmitterBlueprints {
    private data class BlueprintKey(val node: SceneObject, val bindingId: UUID)
    private data class FoundSpec(val node: SceneObject, val bindingId: UUID, val spec: VfxNodeSpec)

    private val entries = LinkedHashMap<BlueprintKey, VfxBehaviorComponent<*>>()

    var behaviors: List<VfxBehaviorComponent<*>> = emptyList()
        private set

    var emitters: List<VfxEmitter> = emptyList()
        private set

    private var watchedScene: Scene? = null
    private var sceneListener: EventListener<SceneChangedEvent>? = null
    private var dirty = true

    fun markDirty() {
        dirty = true
    }

    val hasDraws: Boolean get() = behaviors.any { it.hasDraws }

    val readsLight: Boolean get() = behaviors.any { it.isNodeActive && it.readsLight }

    val isIdle: Boolean get() = behaviors.all { it.isIdle }

    val isFinished: Boolean get() = emitters.all { !it.isNodeActive || it.isFinished }

    private fun watch(scene: Scene) {
        if (watchedScene === scene) return
        unwatch()
        watchedScene = scene
        sceneListener = scene.onChanged.register(
            eventListenerOf { event ->
                if (event.kind != SceneChangedEvent.Kind.TRANSFORM) dirty = true
            })
    }

    private fun unwatch() {
        val scene = watchedScene
        val listener = sceneListener
        if (scene != null && listener != null) scene.onChanged.unregister(listener)
        watchedScene = null
        sceneListener = null
    }

    fun sync(emitter: VfxEmitter, host: SceneVfxEffects) {
        val owner = emitter.owner
        watch(owner.scene)
        if (!dirty) return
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
            val childEnabled = isEnabledUpTo(item.node, owner) && item.node.componentEnabled(item.bindingId)
            val existing = entries[key]
            val behavior = if (existing != null && existing.spec::class == item.spec::class) {
                val wasActive = existing.isNodeActive
                existing.change(item.spec)
                if (childEnabled) existing.resumeBlueprint(host, emitter) else existing.suspendBlueprint()
                if (wasActive != existing.isNodeActive) topologyChanged = true
                existing
            } else {
                if (existing != null) {
                    existing.removeBlueprint()
                    topologyChanged = true
                }
                val created = item.node.scene.context.createLifecycle(
                    item.node,
                    item.bindingId,
                    item.spec
                ) as? VfxBehaviorComponent<*> ?: continue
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

        if (behaviors != nextBehaviors) topologyChanged = true
        behaviors = nextBehaviors
        emitters = nextEmitters
        if (topologyChanged) host.markTopologyDirty()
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
        for (child in parent.children) {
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
