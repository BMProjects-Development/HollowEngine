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

    private val placements = linkedSetOf<ComponentOwner>()
    private val scopes = linkedMapOf<ComponentOwner, Boolean>()

    fun scopeChanged(owner: ComponentOwner, recursive: Boolean) {
        scopes[owner] = recursive || scopes[owner] == true
    }

    fun restoreWorld(root: ComponentOwner) {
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
            val ordered = if (pending.any { it.owner is Scene }) pending.sortedBy { it.owner !is Scene } else pending
            for (entry in ordered) {
                if (entry.store.contains(entry)) entry.attach()
            }
            val failures = SceneFailures()
            for (entry in ordered) {
                if (!entry.store.contains(entry)) continue
                entry.waitingForLoad = false
                val wasIsolated = entry.store.isolatesChildren
                entry.refresh(entry.owner.isActive, failures)
                if (entry.owner is SceneObject && wasIsolated != entry.store.isolatesChildren) {
                    entry.owner.refreshChildrenActivity(failures)
                }
            }
            for ((owner, recursive) in scopes) {
                if (owner.isRemoved) continue
                if (owner is SceneObject && generateSequence(owner.parent) { it.parent }.any { scopes[it] == true }) continue
                owner.refreshComponentScope(failures, recursive)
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
