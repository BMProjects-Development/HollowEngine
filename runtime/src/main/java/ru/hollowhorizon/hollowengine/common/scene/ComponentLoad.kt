package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.CompoundTag

/** Nested prefab mounts and component packets join the current branch load. */
internal fun Scene.loadComponents(block: () -> Unit) {
    if (extensionOrNull<ComponentLoad>() != null) return block()
    val batch = ComponentLoad()
    if (!context.runsLifecycles) return withExtension(batch, block)
    try {
        withExtension(batch) {
            block()
            batch.prepare(this)
        }
        batch.finish(this)
    } catch (failure: Throwable) {
        batch.abort(failure)
        throw failure
    }
}

internal class ComponentLoad {
    private val pending = linkedSetOf<ComponentEntry>()
    private val sections = linkedMapOf<Component, CompoundTag>()

    private val placements = linkedSetOf<SceneObject>()
    private val scopes = linkedSetOf<SceneObject>()

    fun scopeChanged(node: SceneObject) {
        scopes.add(node)
    }

    fun restoreWorld(root: SceneObject) {
        placements.add(root)
    }

    fun prepare(scene: Scene) {
        val state = scene.extensionOrNull<SceneWorldState>() ?: return
        for (root in placements) state.restore(root, this)
    }

    fun stage(entry: ComponentEntry) {
        pending.add(entry)
        entry.waitingForLoad = true
    }

    fun restore(component: Component, tag: CompoundTag) {
        sections[component] = tag
    }

    fun finish(scene: Scene) {
        if (pending.isEmpty() && sections.isEmpty() && scopes.isEmpty()) return
        scene.mutate {
            for ((component, tag) in sections) {
                if (component.owner.component(component.componentId) === component) component.loadSection(tag)
            }
            for (entry in pending) {
                if (entry.store.contains(entry)) entry.attach()
            }
            val failures = SceneFailures()
            for (entry in pending) {
                if (!entry.store.contains(entry)) continue
                entry.waitingForLoad = false
                val wasIsolated = entry.store.isolatesChildren
                entry.refresh(entry.owner.isActive, failures)
                if (entry.owner is SceneObject && wasIsolated != entry.store.isolatesChildren) {
                    entry.owner.refreshChildrenActivity(failures)
                }
            }
            for (node in scopes) {
                if (!node.isRemoved && generateSequence(node.parent) { it.parent }.none { it in scopes }) {
                    node.refreshComponentScope(failures)
                }
            }
            failures.throwIfAny()
        }
    }

    fun abort(failure: Throwable) {
        for (entry in pending.toList().asReversed()) {
            if (!entry.store.contains(entry)) continue
            try {
                entry.store.remove(entry.id)
            } catch (cleanup: Exception) {
                if (cleanup !== failure) failure.addSuppressed(cleanup)
            }
        }
    }
}
