package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.Tag
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.sync.EntityStateSync
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import java.util.EnumMap
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Aggregated summary of stale bindings pruned from one or more scenes after load/reload. */
data class SceneBindingCleanupReport(
    val affectedScenes: Int = 0,
    val droppedComponentTypes: Map<String, Int> = emptyMap(),
    val droppedOverridePaths: Map<String, Int> = emptyMap(),
    val droppedRemovedDefaults: Int = 0,
) {
    val isEmpty: Boolean
        get() = droppedComponentTypes.isEmpty() && droppedOverridePaths.isEmpty() && droppedRemovedDefaults == 0

    internal fun merge(other: SceneBindingCleanupReport): SceneBindingCleanupReport {
        if (other.isEmpty) return this
        if (isEmpty) return other
        val types = LinkedHashMap(droppedComponentTypes)
        other.droppedComponentTypes.forEach { (type, count) -> types[type] = (types[type] ?: 0) + count }
        val overrides = LinkedHashMap(droppedOverridePaths)
        other.droppedOverridePaths.forEach { (path, count) -> overrides[path] = (overrides[path] ?: 0) + count }
        return SceneBindingCleanupReport(
            affectedScenes = affectedScenes + other.affectedScenes,
            droppedComponentTypes = types,
            droppedOverridePaths = overrides,
            droppedRemovedDefaults = droppedRemovedDefaults + other.droppedRemovedDefaults,
        )
    }

    fun formatSummary(side: LogicalSide): String = buildString {
        append("Pruned invalid scene bindings on ").append(side.name.lowercase())
        append(" across ").append(affectedScenes).append(" scene(s)")
        val parts = ArrayList<String>(3)
        if (droppedComponentTypes.isNotEmpty()) {
            val formatted = droppedComponentTypes.entries.joinToString(", ") { (type, count) ->
                if (count == 1) type else "$type x$count"
            }
            parts += "missing component types [$formatted]"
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
                continue
            }
            val removed = if (owner is SceneObject) owner.detachInternal(id, recordDefaultRemoval = false)
            else owner.detach(id)
            if (removed) {
                collector.recordComponentType(SceneComponentData.unknownTypeId(unknown) ?: "<unknown>")
            }
        }
    }

    private fun cleanupNode(node: SceneObject, side: LogicalSide, collector: Collector) {
        if (node.isRemoved || !node.isPersistent) return
        cleanupOwner(node, collector)
        cleanupOverrides(node, side, collector)
        if (node.sourceReady && !node.removedDefaults.isNullOrEmpty()) {
            val defaults = node.defaultComponents.orEmpty()
            val removed = node.removedDefaults!!
            var pruned = 0
            val iterator = removed.iterator()
            while (iterator.hasNext()) {
                if (iterator.next() !in defaults) {
                    iterator.remove()
                    pruned++
                }
            }
            if (pruned > 0) {
                if (removed.isEmpty()) node.removedDefaults = null
                node.markBranchChanged()
                collector.recordRemovedDefaults(pruned)
            }
        }
        for (child in node.children.toList()) {
            cleanupNode(child, side, collector)
        }
    }

    private fun cleanupOverrides(node: SceneObject, side: LogicalSide, collector: Collector) {
        val pending = node.unresolvedOverrides ?: return
        if (node.sourceReady) {
            var changed = false
            val remaining = ListTag()
            var nextIndex = 0
            try {
                while (nextIndex < pending.size) {
                    val entry = pending[nextIndex] as? CompoundTag
                    if (entry == null) {
                        nextIndex++
                        continue
                    }
                    val path = entry.get("path")?.let {
                        runCatching { NBTFormat.deserialize(SceneTreeData.importedPathSerializer, it) }.getOrNull()
                    }
                    val imported = path?.takeIf { it.isNotEmpty() }
                        ?.fold<ScenePathSegment, SceneObject?>(node) { current, segment -> current?.importedChild(segment) }
                    if (imported != null) {
                        SceneTreeData.apply(imported, entry, node.deferredSyncOnly)
                    } else {
                        collector.recordOverride(describeOverride(node, path, entry.get("path")))
                        changed = true
                    }
                    nextIndex++
                }
            } finally {
                while (nextIndex < pending.size) {
                    (pending[nextIndex] as? CompoundTag)?.let { remaining.add(it.copy()) }
                    nextIndex++
                }
                node.unresolvedOverrides = remaining.takeIf { it.isNotEmpty() }
                if (remaining.isEmpty()) node.deferredSyncOnly = false
                if (changed) node.markBranchChanged()
            }
            return
        }

        val source = node.sceneSource
        if (source == null) {
            if (node.hasMountedModel) return
            for (raw in pending) {
                val entry = raw as? CompoundTag ?: continue
                val path = entry.get("path")?.let {
                    runCatching { NBTFormat.deserialize(SceneTreeData.importedPathSerializer, it) }.getOrNull()
                }
                collector.recordOverride(describeOverride(node, path, entry.get("path")))
            }
            node.unresolvedOverrides = null
            node.markBranchChanged()
            return
        }

        val parsed = ScenePrefabs.parse(source.location)
        val evaluated = parsed?.let { ScenePrefabs.evaluate(it, side = side) }
        if (evaluated?.pending == true) return
        if (evaluated == null) {
            for (raw in pending) {
                val entry = raw as? CompoundTag ?: continue
                val path = entry.get("path")?.let {
                    runCatching { NBTFormat.deserialize(SceneTreeData.importedPathSerializer, it) }.getOrNull()
                }
                collector.recordOverride(describeOverride(node, path, entry.get("path")))
            }
            node.unresolvedOverrides = null
            node.markBranchChanged()
        }
    }

    private fun describeOverride(node: SceneObject, path: List<ScenePathSegment>?, rawTag: Tag?): String {
        val ownerLabel = node.sceneSource?.location ?: node.name
        val pathLabel = if (path != null) SceneTreeData.formatOverridePath(path) else rawTag?.toString() ?: "<unknown>"
        return "$ownerLabel -> $pathLabel"
    }

    private class Collector {
        val componentTypes = LinkedHashMap<String, Int>()
        val overridePaths = LinkedHashMap<String, Int>()
        var removedDefaults = 0
        var changed = false

        fun recordComponentType(typeId: String) {
            changed = true
            componentTypes[typeId] = (componentTypes[typeId] ?: 0) + 1
        }

        fun recordOverride(path: String) {
            changed = true
            overridePaths[path] = (overridePaths[path] ?: 0) + 1
        }

        fun recordRemovedDefaults(count: Int) {
            changed = true
            removedDefaults += count
        }

        fun finish(scene: Scene, log: Boolean): SceneBindingCleanupReport {
            if (!changed) return SceneBindingCleanupReport()
            if (scene.context.side == LogicalSide.SERVER) {
                scene.context.capability(Entity::class)?.let(EntityStateSync::markDirty)
            }
            val report = SceneBindingCleanupReport(
                affectedScenes = 1,
                droppedComponentTypes = componentTypes,
                droppedOverridePaths = overridePaths,
                droppedRemovedDefaults = removedDefaults,
            )
            if (log && !report.isEmpty) {
                HollowEngine.LOGGER.warn("{}", report.formatSummary(scene.context.side))
            }
            return report
        }
    }
}
