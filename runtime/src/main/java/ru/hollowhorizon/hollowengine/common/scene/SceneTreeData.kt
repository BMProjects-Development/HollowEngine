package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.builtins.ListSerializer
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.StringTag
import net.minecraft.nbt.Tag
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.scene.migration.applyLegacyModelComponents
import ru.hollowhorizon.hollowengine.common.scene.migration.applyLegacySceneComponents
import ru.hollowhorizon.hollowengine.common.scene.migration.extractLegacyModelComponents
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import java.util.*

/** Saves the authored branch of a world object or sends it to tracked clients. */
internal object SceneTreeData {
    val importedPathSerializer = ListSerializer(ScenePathSegment.serializer())

    fun write(root: SceneObject, syncOnly: Boolean): CompoundTag {
        val components = SceneComponentData.write(root, syncOnly)
        val removed = root.removedDefaults.orEmpty().filter { id ->
            !syncOnly || root.defaultComponents?.get(id)?.value?.let(SceneComponentData::synced) != false
        }
        val children = ListTag()
        val overrides = ListTag()
        root.unresolvedOverrides?.forEach { entry ->
            val copy = (entry as CompoundTag).copy()
            if (syncOnly) retainSyncedComponents(copy)
            overrides.add(copy)
        }
        for (child in root.children) {
            if (!child.isPersistent) continue
            val id = child.createdId
            if (id != null) {
                children.add(writeNode(child, syncOnly).apply { putUUID("id", id) })
            } else {
                val data = write(child, syncOnly)
                if (child.persistedNodeEnabled != child.defaultEnabled) data.putBoolean("enabled", child.persistedNodeEnabled)
                child.importedRestTransform?.let { data.put("pose", writePose(it)) }
                if (!data.isEmpty) {
                    val segment = ScenePathSegment(child.name, checkNotNull(child.importedOccurrence))
                    data.put("path", NBTFormat.serialize(importedPathSerializer, listOf(segment)))
                    overrides.add(data)
                }
            }
        }
        return CompoundTag().apply {
            writeSource(this, root.sceneSource)
            if (!components.isEmpty || children.isNotEmpty()) {
                put("components", components)
                if (children.isNotEmpty()) put("children", children)
            }
            if (overrides.isNotEmpty()) put("overrides", overrides)
            if (removed.isNotEmpty()) {
                put("removedComponents", ListTag().apply {
                    for (id in removed) add(StringTag.valueOf(id.toString()))
                })
            }
        }
    }

    fun writeNode(node: SceneObject, syncOnly: Boolean): CompoundTag =
        write(node, syncOnly).apply {
            if (!contains("components")) put("components", CompoundTag())
            putString("name", node.name)
            putBoolean("enabled", node.persistedNodeEnabled)
            put("pose", writePose(node.persistedPose))
        }

    internal fun readSource(data: CompoundTag): SceneSource? {
        val raw = data.get("source") ?: return null
        if (raw is StringTag) return SceneSource(raw.asString)
        if (raw is CompoundTag) {
            val location = raw.getString("location")
            if (location.isNotBlank() || raw.contains("location")) return SceneSource(location)
        }
        return runCatching { NBTFormat.deserialize(SceneSource.serializer(), raw) }.getOrNull()
    }

    internal fun readLegacyBases(tag: CompoundTag): List<SceneSource> {
        val list = tag.get("bases") as? ListTag ?: return emptyList()
        return list.mapNotNull { entry ->
            when (entry) {
                is StringTag -> SceneSource(entry.asString)
                is CompoundTag -> entry.getString("location").takeIf(String::isNotBlank)?.let(::SceneSource)
                else -> null
            }
        }
    }

    internal fun writeSource(tag: CompoundTag, source: SceneSource?) {
        tag.remove("source")
        tag.remove("sources")
        source?.let { tag.putString("source", it.location) }
    }

    fun apply(root: SceneObject, data: CompoundTag, syncOnly: Boolean) {
        if (!data.isEmpty && !data.contains("components") && !data.contains("children") && !data.contains("overrides") &&
            !data.contains("removedComponents") && !data.contains("source") && !data.contains("sources")
        ) {
            applyLegacySceneComponents(root, data, syncOnly)
            return
        }
        val incoming = HashSet<UUID>()
        val placements = ArrayList<NodeState>()
        val state = readNode(root, data, incoming, placements, root)
        val changed = placements.filter { entry ->
            val node = entry.node
            node != null && (node.parent !== entry.parent?.node || node.name != entry.name)
        }
        val failures = SceneFailures()
        root.scene.mutate {
            for (entry in changed) checkNotNull(entry.node).unlinkForReconciliation()
            prune(root, incoming, failures)
            for (entry in changed) prune(checkNotNull(entry.node), incoming, failures)
            for (entry in placements) {
                val parent = checkNotNull(entry.parent?.node)
                val node = entry.node
                if (node == null) {
                    entry.node = root.scene.createObject(parent, entry.name, entry.id).also {
                        it.linkReconciled(parent, entry.name)
                    }
                } else if (node.parent !== parent || node.name != entry.name) {
                    node.linkReconciled(parent, entry.name)
                }
            }
            orderChildren(state)
            for (entry in changed) checkNotNull(entry.node).refreshActivity(failures)
        }
        failures.throwIfAny()
        applyNode(state, syncOnly)
        if (!syncOnly &&
            !root.scene.context.preserveUnresolvedBindings &&
            SceneBindingsLifecycle.areResourcesLoaded(root.scene.context.side)
        ) {
            SceneBindingCleanup.cleanupBranch(root, log = true)
        }
    }

    private class NodeState(
        var node: SceneObject?,
        val data: CompoundTag,
        val name: String,
        val id: UUID?,
        val parent: NodeState?,
    ) {
        val children = ArrayList<NodeState>()
        var deferredOverrides: ListTag? = null
    }

    private fun readNode(
        root: SceneObject, data: CompoundTag, incoming: MutableSet<UUID>, placements: MutableList<NodeState>,
        node: SceneObject?, parent: NodeState? = null, id: UUID? = null, name: String = node?.name.orEmpty(),
    ): NodeState {
        val state = NodeState(node, data, name, id, parent)
        if (id != null) placements.add(state)
        val names = node?.children.orEmpty().filter { it.isPersistent && it.createdId == null }.mapTo(HashSet()) { it.name }
        for (entry in data.compounds("children")) {
            if (!entry.hasUUID("id")) continue
            val childId = entry.getUUID("id")
            val childName = entry.getString("name")
            if (childName.isBlank() || childName in names || childId in incoming) continue
            val address = SceneAddress(childId)
            val child = root.scene.resolve(address)
            if (child === root || child != null && (!child.isPersistent || root.resolveEditTarget(address) == null)) continue
            incoming.add(childId)
            names.add(childName)
            state.children.add(
                readNode(
                    root,
                    entry,
                    incoming,
                    placements,
                    child,
                    state,
                    childId,
                    childName
                )
            )
        }
        val overrides = HashMap<SceneObject, CompoundTag>()
        val incomingSource = readSource(data)
        val sourceMatches = incomingSource == node?.sceneSource
        val sourceLoaded = node != null && sourceMatches && (node.enclosingSourceReady() || node.modelSource != null)
        val droppedPaths = if (sourceLoaded) ArrayList<String>() else null
        for (entry in data.compounds("overrides")) {
            val path = entry.get("path")?.let { raw ->
                runCatching { NBTFormat.deserialize(importedPathSerializer, raw) }.getOrNull()
            }
            val direct = if (sourceMatches) path?.firstOrNull()?.let { checkNotNull(node).importedChild(it) } else null
            val resolved = if (direct != null && path != null) {
                if (path.size == 1) direct
                else path.drop(1).fold<ScenePathSegment, SceneObject?>(direct) { cur, seg -> cur?.importedChild(seg) }
            } else null
            if (resolved != null && direct != null && path != null) {
                if (path.size == 1) {
                    val existingNested = overrides[direct]?.get("overrides") as? ListTag
                    val copy = entry.copy()
                    if (existingNested != null && existingNested.isNotEmpty()) {
                        val mergedNested = copy.getList("overrides", Tag.TAG_COMPOUND.toInt())
                        mergedNested.addAll(existingNested)
                        copy.put("overrides", mergedNested)
                    }
                    overrides[direct] = copy
                } else {
                    val bucket = overrides.getOrPut(direct) { CompoundTag() }
                    val nested = bucket.getList("overrides", Tag.TAG_COMPOUND.toInt())
                    nested.add(entry.copy().apply {
                        put("path", NBTFormat.serialize(importedPathSerializer, path.drop(1)))
                    })
                    bucket.put("overrides", nested)
                }
            } else if (sourceLoaded) {
                droppedPaths?.add(if (path != null) formatOverridePath(path) else entry.get("path")?.toString() ?: "<unknown>")
            } else {
                val unresolved = state.deferredOverrides ?: ListTag().also { state.deferredOverrides = it }
                unresolved.add(entry.copy())
            }
        }
        if (!droppedPaths.isNullOrEmpty() && node != null) {
            HollowEngine.LOGGER.warn(
                "Dropping {} unresolved override(s) under '{}': target node(s) no longer exist [{}]",
                droppedPaths.size,
                node.name,
                droppedPaths.joinToString(", "),
            )
        }
        if (node == null) return state
        for (child in node.children) {
            if (child.isPersistent && child.createdId == null && sourceMatches) {
                state.children.add(
                    readNode(
                        root,
                        overrides[child] ?: CompoundTag(),
                        incoming,
                        placements,
                        child,
                        state
                    )
                )
            }
        }
        return state
    }

    private fun prune(
        node: SceneObject,
        incoming: Set<UUID>,
        failures: SceneFailures,
    ) {
        for (child in node.children) {
            if (!child.isPersistent) continue
            if (child.createdId != null && child.createdId !in incoming) {
                child.removeInternal(failures)
            } else prune(child, incoming, failures)
        }
    }

    private fun orderChildren(state: NodeState) {
        if (state.children.isEmpty()) return
        val node = checkNotNull(state.node)
        val ordered = state.children.mapNotNull {
            it.node?.takeIf { child -> it.id != null && child.isPersistent && child.physicalParent === node }
        }
        node.orderReconciledChildren(ordered)
        for (child in state.children) orderChildren(child)
    }

    private fun applyNode(state: NodeState, syncOnly: Boolean) {
        val node = checkNotNull(state.node)
        val data = state.data
        val pose = (data.get("pose") as? CompoundTag)?.let { readPose(it) }
        if (node.createdId == null) {
            if (pose != null && !pose.hasSamePoseAs(node.importedRestTransform) || pose == null && node.importedRestTransform != null) node.setImportedRestTransform(
                pose
            )
            val nextEnabled = if (data.contains("enabled")) data.getBoolean("enabled") else node.defaultEnabled
            if (node.persistedNodeEnabled != nextEnabled) node.setEnabled(nextEnabled)
        } else {
            if (state.parent == null) data.getString("name").takeIf(String::isNotBlank)?.let { node.rename(it) }
            if (data.contains("enabled")) {
                val nextEnabled = data.getBoolean("enabled")
                if (node.persistedNodeEnabled != nextEnabled) node.setEnabled(nextEnabled)
            }
            if (pose != null && !node.persistedPose.hasSamePoseAs(pose)) node.setLocalTransform(pose)
        }
        node.deferredSyncOnly = syncOnly
        if (node.unresolvedOverrides != state.deferredOverrides) {
            node.unresolvedOverrides = state.deferredOverrides
            node.markBranchChanged()
        }
        if (!node.isSynthetic) {
            val incomingSource = readSource(data)
            if (node.sceneSource != incomingSource) node.setSceneSource(incomingSource)
        }
        val removed = data.getList("removedComponents", Tag.TAG_STRING.toInt())
            .mapNotNullTo(LinkedHashSet()) { tag -> runCatching { UUID.fromString(tag.asString) }.getOrNull() }
        var components = data.getCompound("components")
        val legacyModels = if (!syncOnly && components.allKeys.any { components.getCompound(it).getString("type") == "hollowengine:model" }) {
            components = components.copy()
            extractLegacyModelComponents(components)
        } else {
            emptyList()
        }
        SceneComponentData.apply(node, components, syncOnly, removed)
        if (legacyModels.isNotEmpty()) applyLegacyModelComponents(node, legacyModels)
        for (child in state.children) applyNode(child, syncOnly)
    }

    private fun retainSyncedComponents(node: CompoundTag) {
        val components = node.getCompound("components")
        for (id in components.allKeys.toList()) {
            if (!SceneComponentData.syncedEntry(components.getCompound(id))) components.remove(id)
        }
        for (child in node.compounds("children")) retainSyncedComponents(child)
        for (override in node.compounds("overrides")) retainSyncedComponents(override)
    }

    internal fun retainSourceOverrides(owner: SceneObject) {
        if (!owner.sourceReady) return
        val current = write(owner, syncOnly = false)
        val overrides = current.getList("overrides", Tag.TAG_COMPOUND.toInt())
        owner.unresolvedOverrides = if (overrides.isNotEmpty()) overrides else null
        owner.deferredSyncOnly = false
        owner.sourceReady = false
    }

    internal fun applyDeferredOverrides(owner: SceneObject, syncOnly: Boolean) {
        val pending = owner.unresolvedOverrides ?: return
        val remaining = ListTag()
        val droppedPaths = if (owner.sourceReady) ArrayList<String>() else null
        var nextIndex = 0
        try {
            while (nextIndex < pending.size) {
                val entry = pending[nextIndex] as? CompoundTag
                if (entry == null) {
                    nextIndex++
                    continue
                }
                val path = entry.get("path")?.let {
                    runCatching { NBTFormat.deserialize(importedPathSerializer, it) }.getOrNull()
                }
                val imported = path?.takeIf { it.isNotEmpty() }
                    ?.fold<ScenePathSegment, SceneObject?>(owner) { current, segment -> current?.importedChild(segment) }
                if (imported != null) {
                    apply(imported, entry, syncOnly)
                } else if (owner.sourceReady) {
                    droppedPaths?.add(if (path != null) formatOverridePath(path) else entry.get("path")?.toString() ?: "<unknown>")
                } else {
                    remaining.add(entry.copy())
                }
                nextIndex++
            }
        } finally {
            while (nextIndex < pending.size) {
                (pending[nextIndex] as? CompoundTag)?.let { remaining.add(it.copy()) }
                nextIndex++
            }
            owner.unresolvedOverrides = remaining.takeIf { it.isNotEmpty() }
            if (!droppedPaths.isNullOrEmpty()) {
                HollowEngine.LOGGER.warn(
                    "Dropping {} unresolved override(s) under '{}': target node(s) no longer exist [{}]",
                    droppedPaths.size,
                    owner.name,
                    droppedPaths.joinToString(", "),
                )
            }
        }
    }

    internal fun formatOverridePath(path: List<ScenePathSegment>): String =
        path.joinToString("/") { seg -> if (seg.occurrence == 1) seg.name else "${seg.name}#${seg.occurrence}" }

    private fun CompoundTag.compounds(key: String): List<CompoundTag> =
        getList(key, Tag.TAG_COMPOUND.toInt()).map { it as CompoundTag }

    fun writePose(transform: TrsTransformF): CompoundTag = NBTFormat.serialize(
        SceneTransformSerializer, transform,
    ) as CompoundTag

    fun readPose(tag: CompoundTag, destination: TrsTransformF = TrsTransformF()): TrsTransformF? {
        val pose = runCatching { NBTFormat.deserialize(SceneTransformSerializer, tag) }.getOrNull() ?: return null
        return pose.copyValidatedPoseTo(destination)
    }
}
