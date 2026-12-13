package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.sync.EntityStateSync
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import java.util.EnumMap
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Aggregated summary of bindings rehydrated, preserved, or pruned from one or more scenes after load/reload. */
data class SceneBindingCleanupReport(
    val affectedScenes: Int = 0,
    val preservedComponentTypes: Map<String, Int> = emptyMap(),
    val rehydratedComponentTypes: Map<String, Int> = emptyMap(),
    val droppedOverridePaths: Map<String, Int> = emptyMap(),
    val droppedRemovedDefaults: Int = 0,
) {
    val isEmpty: Boolean
        get() = preservedComponentTypes.isEmpty() &&
            rehydratedComponentTypes.isEmpty() &&
            droppedOverridePaths.isEmpty() &&
            droppedRemovedDefaults == 0

    internal fun merge(other: SceneBindingCleanupReport): SceneBindingCleanupReport {
        if (other.isEmpty) return this
        if (isEmpty) return other
        val preserved = LinkedHashMap(preservedComponentTypes)
        other.preservedComponentTypes.forEach { (type, count) -> preserved[type] = (preserved[type] ?: 0) + count }
        val rehydrated = LinkedHashMap(rehydratedComponentTypes)
        other.rehydratedComponentTypes.forEach { (type, count) -> rehydrated[type] = (rehydrated[type] ?: 0) + count }
        val overrides = LinkedHashMap(droppedOverridePaths)
        other.droppedOverridePaths.forEach { (path, count) -> overrides[path] = (overrides[path] ?: 0) + count }
        return SceneBindingCleanupReport(
            affectedScenes = affectedScenes + other.affectedScenes,
            preservedComponentTypes = preserved,
            rehydratedComponentTypes = rehydrated,
            droppedOverridePaths = overrides,
            droppedRemovedDefaults = droppedRemovedDefaults + other.droppedRemovedDefaults,
        )
    }

    fun formatSummary(side: LogicalSide): String = buildString {
        append("Reconciled scene bindings on ").append(side.name.lowercase())
        append(" across ").append(affectedScenes).append(" scene(s)")
        val parts = ArrayList<String>(4)
        if (preservedComponentTypes.isNotEmpty()) {
            val formatted = preservedComponentTypes.entries.joinToString(", ") { (type, count) ->
                if (count == 1) type else "$type x$count"
            }
            parts += "preserved missing component types [$formatted]"
        }
        if (rehydratedComponentTypes.isNotEmpty()) {
            val formatted = rehydratedComponentTypes.entries.joinToString(", ") { (type, count) ->
                if (count == 1) type else "$type x$count"
            }
            parts += "rehydrated component types [$formatted]"
        }
        if (droppedOverridePaths.isNotEmpty()) {
            val formatted = droppedOverridePaths.entries.joinToString(", ") { (path, count) ->
                if (count == 1) path else "$path x$count"
            }
            parts += "unresolved overrides [$formatted]"
        }
        if (droppedRemovedDefaults > 0) {
            parts += "stale removed component markers ($droppedRemovedDefaults)"
        }
        if (parts.isNotEmpty()) append(": ").append(parts.joinToString("; "))
    }
}

/** Tracks whether all mods/addons and resources have finished loading on each [LogicalSide]. */
object SceneBindingsLifecycle {
    private val readyBySide = LogicalSide.entries.associateWithTo(EnumMap(LogicalSide::class.java)) {
        AtomicBoolean(false)
    }

    fun markResourcesLoaded(side: LogicalSide) {
        readyBySide.getValue(side).set(true)
    }

    fun resetResourcesLoaded(side: LogicalSide) {
        readyBySide.getValue(side).set(false)
    }

    fun areResourcesLoaded(side: LogicalSide): Boolean = readyBySide.getValue(side).get()
}

/** Rehydrates late-registered bindings or prunes obsolete component types and unresolvable paths with grouped diagnostics. */
object SceneBindingCleanup {
    fun cleanup(scene: Scene, log: Boolean = false): SceneBindingCleanupReport {
        if (scene.isClosed || scene.context.preserveUnresolvedBindings) return SceneBindingCleanupReport()
        val collector = Collector()
        cleanupOwner(scene, collector)
        for (root in scene.children.toList()) {
            if (root.isPersistent && !root.isRemoved) cleanupNode(root, scene.context.side, collector)
        }
        return collector.finish(scene, log)
    }

    fun cleanupBranch(root: SceneObject, log: Boolean = false): SceneBindingCleanupReport {
        val scene = root.scene
        if (scene.isClosed || root.isRemoved || scene.context.preserveUnresolvedBindings) {
            return SceneBindingCleanupReport()
        }
        val collector = Collector()
        cleanupNode(root, scene.context.side, collector)
        return collector.finish(scene, log)
    }

    fun cleanupAll(side: LogicalSide, log: Boolean = true): SceneBindingCleanupReport {
        var summary = SceneBindingCleanupReport()
        for (scene in Scene.liveScenes(side)) {
            summary = summary.merge(cleanup(scene, log = false))
        }
        if (log && !summary.isEmpty) {
            HollowEngine.LOGGER.warn("{}", summary.formatSummary(side))
        }
        return summary
    }

    private fun cleanupOwner(owner: ComponentOwner, collector: Collector) {
        val unknowns = when (owner) {
            is Scene -> owner.unknownComponents()
            is SceneObject -> owner.unknownComponents()
            else -> emptyMap()
        }
        for ((id, unknown) in unknowns) {
            val raw = SceneComponentData.unknownRawTag(unknown)
            val key = raw?.getString("type")?.let(ResourceLocation::tryParse)
            if (raw != null && key != null && ComponentDescriptorRegistry.descriptorOrNull(key) != null &&
                SceneComponentData.set(owner, id, raw, syncOnly = false, replace = true)
            ) {
                if (owner is SceneObject && owner.defaultComponentEntry(id)?.value === unknown) {
                    val component = requireNotNull(owner.component(id))
                    owner.defaultComponents?.set(id, DefaultComponent(component, owner.componentEnabled(id)))
                }
                collector.recordRehydratedComponentType(key.toString())
                continue
            }
            collector.recordPreservedComponentType(SceneComponentData.unknownTypeId(unknown) ?: "<unknown>")
        }
    }

    private fun cleanupNode(node: SceneObject, side: LogicalSide, collector: Collector) {
        if (node.isRemoved || !node.isPersistent) return
        node.scene.loadComponents {
            cleanupOwner(node, collector)
        }
        cleanupOverrides(node, side, collector)
        if (node.sourceReady && !node.removedDefaults.isNullOrEmpty()) {
            val defaults = node.defaultComponents.orEmpty()
            val removed = node.removedDefaults!!
            val pruned = linkedSetOf<UUID>()
            val iterator = removed.iterator()
            while (iterator.hasNext()) {
                val id = iterator.next()
                if (id !in defaults) {
                    iterator.remove()
                    pruned += id
                }
            }
            if (pruned.isNotEmpty()) {
                if (removed.isEmpty()) node.removedDefaults = null
                node.removedDefaultsChanged { pruned }
                collector.recordRemovedDefaults(pruned.size)
            }
        }
        for (child in node.children.toList()) {
            cleanupNode(child, side, collector)
        }
    }

    private fun cleanupOverrides(node: SceneObject, side: LogicalSide, collector: Collector) {
        val pending = node.unresolvedOps ?: return
        if (node.sourceReady) {
            val dropped = SceneTreeData.applyDeferredOverrides(node, node.deferredSyncOnly, logDropped = false)
            for (pathLabel in dropped) {
                val ownerLabel = node.sceneSource?.location ?: node.name
                collector.recordOverride("$ownerLabel -> $pathLabel")
            }
            if (node.unresolvedOps == null) node.deferredSyncOnly = false
            if (dropped.isNotEmpty()) node.hierarchyChanged(node.isPersistent)
            return
        }

        val source = node.sceneSource
        if (source == null) {
            if (node.hasMountedModel) return
            for (op in pending) {
                collector.recordOverride(describeOverride(node, op.targetPath))
            }
            node.unresolvedOps = null
            node.hierarchyChanged(node.isPersistent)
            return
        }

        val parsed = ScenePrefabs.parse(source.location)
        val evaluated = parsed?.let { ScenePrefabs.evaluate(it, side = side) }
        if (evaluated == null || evaluated.pending) return
    }

    private fun describeOverride(node: SceneObject, path: List<ScenePathSegment>): String {
        val ownerLabel = node.sceneSource?.location ?: node.name
        val pathLabel = SceneTreeData.formatOverridePath(path).ifEmpty { "<root>" }
        return "$ownerLabel -> $pathLabel"
    }

    private class Collector {
        val preservedComponentTypes = LinkedHashMap<String, Int>()
        val rehydratedComponentTypes = LinkedHashMap<String, Int>()
        val overridePaths = LinkedHashMap<String, Int>()
        var removedDefaults = 0
        var mutated = false

        fun recordPreservedComponentType(typeId: String) {
            preservedComponentTypes[typeId] = (preservedComponentTypes[typeId] ?: 0) + 1
        }

        fun recordRehydratedComponentType(typeId: String) {
            mutated = true
            rehydratedComponentTypes[typeId] = (rehydratedComponentTypes[typeId] ?: 0) + 1
        }

        fun recordOverride(path: String) {
            mutated = true
            overridePaths[path] = (overridePaths[path] ?: 0) + 1
        }

        fun recordRemovedDefaults(count: Int) {
            mutated = true
            removedDefaults += count
        }

        fun finish(scene: Scene, log: Boolean): SceneBindingCleanupReport {
            val report = SceneBindingCleanupReport(
                affectedScenes = 1,
                preservedComponentTypes = preservedComponentTypes,
                rehydratedComponentTypes = rehydratedComponentTypes,
                droppedOverridePaths = overridePaths,
                droppedRemovedDefaults = removedDefaults,
            )
            if (report.isEmpty) return SceneBindingCleanupReport()
            if (mutated && scene.context.side == LogicalSide.SERVER) {
                scene.context.capability(Entity::class)?.let(EntityStateSync::markDirty)
            }
            if (log) {
                HollowEngine.LOGGER.warn("{}", report.formatSummary(scene.context.side))
            }
            return report
        }
    }
}
