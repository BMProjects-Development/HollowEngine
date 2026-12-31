package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.common.events.LogicalSide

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
    private val variantRoots = linkedSetOf<SceneObject>()
    private val mounts = linkedMapOf<ComponentOwner, SceneSource>()
    private val scopes = linkedMapOf<ComponentOwner, Boolean>()

    fun scopeChanged(owner: ComponentOwner, recursive: Boolean) {
        scopes[owner] = recursive || scopes[owner] == true
    }

    fun restoreWorld(root: ComponentOwner) {
        placements.add(root)
    }

    /** Apply authored variant patches once, after all nested sources and structure are present. */
    fun patchVariant(root: SceneObject) {
        if (root.worldVariant == null) return
        if (!root.scene.context.runsLifecycles) root.worldVariant?.applyPatches(root)
        else variantRoots += root
    }

    fun sourceMounted(owner: ComponentOwner, source: SceneSource, evaluated: EvaluatedPrefab) {
        if (owner.scene.context.side != LogicalSide.SERVER || evaluated.pending ||
            evaluated.diagnostics.any { it.op == null }) return
        mounts[owner] = source
    }

    fun prepare(scene: Scene) {
        while (true) {
            val root = variantRoots.firstOrNull()
            if (root != null) {
                variantRoots.remove(root)
                if (!root.isRemoved) root.worldVariant?.applyPatches(root)
                continue
            }
            val (owner, source) = mounts.entries.firstOrNull() ?: break
            mounts.remove(owner)
            if (owner.isRemoved) continue
            val current = when (owner) {
                is SceneObject -> owner.sceneSource.takeIf { owner.sourceReady }
                is Scene -> owner.sceneSource.takeIf { owner.prefabMount.sourceReady }
                else -> null
            }
            if (current != source) continue
            val stateOwner = (owner as? SceneObject)?.placementRoot() ?: owner
            val state = scene.extensionOrNull<SceneWorldState>()
            SceneSourceMountedEvent.post(SceneSourceMountedEvent(owner, source, stateOwner, state?.pendingState(stateOwner)))
        }
        val state = scene.extensionOrNull<SceneWorldState>()
        if (state != null) for (root in placements) state.restore(root, this)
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
