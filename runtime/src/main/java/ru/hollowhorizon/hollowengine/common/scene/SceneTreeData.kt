package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.builtins.ListSerializer
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.StringTag
import net.minecraft.nbt.Tag
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.scene.migration.applyLegacySceneComponents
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
        val mounts = root.mounts?.let { if (syncOnly) syncedMounts(it) else it.copy() } ?: CompoundTag()
        for (child in root.children) {
            val mount = child.modelMountKey
            if (mount != null) {
                if (child.sourceReady) {
                    val data = write(child, syncOnly)
                    mounts.put(mount.toString(), data)
                }
                continue
            }
            val id = child.createdId
            if (id != null) {
                children.add(writeNode(child, syncOnly).apply { putUUID("id", id) })
            } else {
                val data = write(child, syncOnly)
                if (child.enabled != child.defaultEnabled) data.putBoolean("enabled", child.enabled)
                child.importedRestTransform?.let { data.put("pose", writePose(it)) }
                if (!data.isEmpty) {
                    val segment = ScenePathSegment(child.name, checkNotNull(child.importedOccurrence))
                    data.put("path", NBTFormat.serialize(importedPathSerializer, listOf(segment)))
                    overrides.add(data)
                }
            }
        }
        return CompoundTag().apply {
            if (!root.isModelMount) {
                writeSource(this, root.sceneSource)
            }
            if (!components.isEmpty || children.isNotEmpty()) {
                put("components", components)
                if (children.isNotEmpty()) put("children", children)
            }
            if (overrides.isNotEmpty()) put("overrides", overrides)
            if (!mounts.isEmpty) put("mounts", mounts)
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
            putBoolean("enabled", node.enabled)
            put("pose", writePose(node.localTransform))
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
            !data.contains("mounts") && !data.contains("removedComponents") && !data.contains("source") &&
            !data.contains("sources")
        ) {
            applyLegacySceneComponents(root, data, syncOnly)
            return
        }
        val incoming = HashSet<UUID>()
        val placements = ArrayList<NodeState>()
        val managedMounts = HashSet<SceneObject>()
        val state = readNode(root, data, incoming, placements, managedMounts, root)
        val changed = placements.filter { entry ->
            val node = entry.node
            node != null && (node.parent !== entry.parent?.node || node.name != entry.name)
        }
        val failures = SceneFailures()
        root.scene.mutate {
            for (entry in changed) checkNotNull(entry.node).unlinkForReconciliation()
            prune(root, incoming, managedMounts, failures)
            for (entry in changed) prune(checkNotNull(entry.node), incoming, managedMounts, failures)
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
    }

    private class NodeState(
        var node: SceneObject?,
        val data: CompoundTag,
        val name: String,
        val id: UUID?,
        val parent: NodeState?,
    ) {
        val children = ArrayList<NodeState>()
        var deferredMounts: CompoundTag? = null
        var deferredOverrides: ListTag? = null
    }

    private fun readNode(
        root: SceneObject, data: CompoundTag, incoming: MutableSet<UUID>, placements: MutableList<NodeState>,
        managedMounts: MutableSet<SceneObject>,
        node: SceneObject?, parent: NodeState? = null, id: UUID? = null, name: String = node?.name.orEmpty(),
    ): NodeState {
        val state = NodeState(node, data, name, id, parent)
        if (id != null) placements.add(state)
        val names = node?.children.orEmpty().filter { it.createdId == null }.mapTo(HashSet()) { it.name }
        for (entry in data.compounds("children")) {
            if (!entry.hasUUID("id")) continue
            val childId = entry.getUUID("id")
            val childName = entry.getString("name")
            if (childName.isBlank() || childName in names || childId in incoming) continue
            val address = SceneAddress(childId)
            val child = root.scene.resolve(address)
            if (child === root || child?.isModelMount == true || child != null && root.resolveEditTarget(address) == null) continue
            incoming.add(childId)
            names.add(childName)
            state.children.add(
                readNode(
                    root,
                    entry,
                    incoming,
                    placements,
                    managedMounts,
                    child,
                    state,
                    childId,
                    childName
                )
            )
        }
        val mounts = (data.get("mounts") as? CompoundTag)?.copy()
        state.deferredMounts = mounts
        val overrides = HashMap<SceneObject, CompoundTag>()
        val incomingSource = readSource(data)
        val sourceMatches = node?.isModelMount == true && incomingSource == null || incomingSource == node?.sceneSource
        val sourceLoaded = node != null && sourceMatches && (node.enclosingSourceReady() || node.modelSource != null)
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
                HollowEngine.LOGGER.warn(
                    "Dropping unresolved override {} under '{}': target node no longer exists",
                    path ?: entry.get("path"),
                    node.name,
                )
            } else {
                val unresolved = state.deferredOverrides ?: ListTag().also { state.deferredOverrides = it }
                unresolved.add(entry.copy())
            }
        }
        if (node == null) return state
        for (child in node.children) {
            val mountKey = child.modelMountKey
            if (mountKey != null && child.sourceReady) {
                val contents = mounts?.get(mountKey.toString()) as? CompoundTag ?: continue
                managedMounts.add(child)
                state.children.add(readNode(root, contents, incoming, placements, managedMounts, child, state))
                mounts.remove(mountKey.toString())
            } else if (child.createdId == null && sourceMatches) {
                state.children.add(
                    readNode(
                        root,
                        overrides[child] ?: CompoundTag(),
                        incoming,
                        placements,
                        managedMounts,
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
        managedMounts: Set<SceneObject>,
        failures: SceneFailures,
    ) {
        for (child in node.children) {
            if (child.isModelMount) {
                if (child in managedMounts) prune(child, incoming, managedMounts, failures)
            } else if (child.createdId != null && child.createdId !in incoming) {
                child.removeInternal(failures)
            } else prune(child, incoming, managedMounts, failures)
        }
    }

    private fun orderChildren(state: NodeState) {
        if (state.children.isEmpty()) return
        val node = checkNotNull(state.node)
        val ordered = state.children.mapNotNull {
            it.node?.takeIf { child -> it.id != null && child.physicalParent === node }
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
            node.setEnabled(if (data.contains("enabled")) data.getBoolean("enabled") else node.defaultEnabled)
        } else {
            if (state.parent == null) data.getString("name").takeIf(String::isNotBlank)?.let { node.rename(it) }
            if (data.contains("enabled")) node.setEnabled(data.getBoolean("enabled"))
            if (pose != null && !pose.hasSamePoseAs(node.localTransform)) node.localTransform.set(pose)
        }
        node.deferredSyncOnly = syncOnly
        if (node.unresolvedOverrides != state.deferredOverrides) {
            node.unresolvedOverrides = state.deferredOverrides
            node.markBranchChanged()
        }
        if (!node.isModelMount && !node.isSynthetic) {
            val incomingSource = readSource(data)
            if (node.sceneSource != incomingSource) node.setSceneSource(incomingSource)
        }
        val removed = data.getList("removedComponents", Tag.TAG_STRING.toInt())
            .mapNotNullTo(LinkedHashSet()) { tag -> runCatching { UUID.fromString(tag.asString) }.getOrNull() }
        SceneComponentData.apply(node, data.getCompound("components"), syncOnly, removed)
        storeMounts(node, state.deferredMounts)
        for (child in state.children) applyNode(child, syncOnly)
    }

    internal fun updateMounts(owner: SceneObject, mounts: CompoundTag, syncOnly: Boolean) {
        storeMounts(owner, mounts)
        for (mount in owner.children) {
            if (mount.sourceReady) applyMount(mount, syncOnly)
        }
    }

    private fun storeMounts(owner: SceneObject, mounts: CompoundTag?) {
        val next = mounts?.takeUnless { it.isEmpty }
        if (owner.mounts != next) {
            owner.mounts = next?.copy()
            owner.markBranchChanged()
        }
    }

    internal fun hasMountTarget(owner: SceneObject, key: UUID, target: UUID): Boolean {
        fun contains(node: CompoundTag): Boolean {
            if (node.hasUUID("id") && node.getUUID("id") == target) return true
            if (node.compounds("children").any(::contains) || node.compounds("overrides").any(::contains)) return true
            val mounts = node.get("mounts") as? CompoundTag ?: return false
            return mounts.allKeys.any { contains(mounts.getCompound(it)) }
        }

        val data = owner.mounts?.get(key.toString()) as? CompoundTag ?: return false
        return contains(data)
    }

    internal fun syncedMounts(mounts: CompoundTag): CompoundTag {
        val filtered = mounts.copy()
        retainSyncedMounts(filtered)
        return filtered
    }

    private fun retainSyncedMounts(entries: CompoundTag) {
        for (key in entries.allKeys.toList()) {
            val node = entries.get(key) as? CompoundTag
            if (node == null) entries.remove(key) else retainSyncedComponents(node)
        }
    }

    private fun retainSyncedComponents(node: CompoundTag) {
        val components = node.getCompound("components")
        for (id in components.allKeys.toList()) {
            if (!SceneComponentData.syncedEntry(components.getCompound(id))) components.remove(id)
        }
        for (child in node.compounds("children")) retainSyncedComponents(child)
        for (override in node.compounds("overrides")) retainSyncedComponents(override)
        (node.get("mounts") as? CompoundTag)?.let(::retainSyncedMounts)
    }

    internal fun activateMount(mount: SceneObject, syncOnly: Boolean) {
        if (!mount.isModelMount) return
        mount.sourceReady = true
        applyMount(mount, syncOnly)
    }

    internal fun retainMountForReload(mount: SceneObject) {
        if (!mount.sourceReady) return
        val owner = mount.parent ?: return
        val key = checkNotNull(mount.modelMountKey).toString()
        val pending = owner.mounts ?: CompoundTag().also { owner.mounts = it }
        pending.put(key, write(mount, syncOnly = false))
        mount.sourceReady = false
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
        owner.unresolvedOverrides = null
        val remaining = ListTag()
        for (raw in pending) {
            val entry = raw as? CompoundTag ?: continue
            val path = entry.get("path")?.let {
                runCatching { NBTFormat.deserialize(importedPathSerializer, it) }.getOrNull()
            }
            val imported = path?.takeIf { it.isNotEmpty() }
                ?.fold<ScenePathSegment, SceneObject?>(owner) { current, segment -> current?.importedChild(segment) }
            if (imported != null) {
                apply(imported, entry, syncOnly)
            } else if (owner.sourceReady) {
                HollowEngine.LOGGER.warn(
                    "Dropping unresolved override {} under '{}': target node no longer exists",
                    path ?: entry.get("path"),
                    owner.name,
                )
            } else {
                remaining.add(entry.copy())
            }
        }
        owner.unresolvedOverrides = remaining.takeIf { it.isNotEmpty() }
    }

    private fun applyMount(mount: SceneObject, syncOnly: Boolean) {
        val owner = mount.parent ?: return
        val pending = owner.mounts ?: return
        val key = checkNotNull(mount.modelMountKey).toString()
        if (!pending.contains(key)) return
        val contents = pending.getCompound(key).copy()
        if (!contents.contains("components")) contents.put("components", CompoundTag())
        apply(mount, contents, syncOnly)
        pending.remove(key)
        if (pending.isEmpty) owner.mounts = null
    }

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
