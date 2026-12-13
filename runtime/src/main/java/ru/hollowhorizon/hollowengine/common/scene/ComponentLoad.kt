package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.CompoundTag

/** Nested prefab mounts and component packets join the current branch load. */
internal fun Scene.loadComponents(block: () -> Unit) {
    if (!context.runsLifecycles || extensionOrNull<ComponentLoad>() != null) return block()
    val batch = ComponentLoad()
    try {
        withExtension(batch, block)
        batch.finish(this)
    } catch (failure: Throwable) {
        batch.abort(failure)
        throw failure
    }
}

internal class ComponentLoad {
    private val pending = linkedSetOf<ComponentEntry>()
    private val sections = linkedMapOf<Component, CompoundTag>()

    fun stage(entry: ComponentEntry) {
        pending.add(entry)
        entry.waitingForLoad = true
    }

    fun restore(component: Component, tag: CompoundTag) {
        sections[component] = tag
    }

    fun finish(scene: Scene) {
        if (pending.isEmpty() && sections.isEmpty()) return
        scene.extensionOrNull<SceneWorldState>()?.let { state ->
            for (entry in pending) if (entry.store.contains(entry)) state.restore(entry, this)
        }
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
