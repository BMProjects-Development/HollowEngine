@file:UseSerializers(ForCompoundNBT::class)

package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.UseSerializers
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.NbtIo
import net.minecraft.nbt.SnbtPrinterTagVisitor
import net.minecraft.nbt.Tag
import net.minecraft.nbt.TagParser
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForCompoundNBT
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID

/**
 * Reusable scene asset described by an optional single inherited [base] prefab and an ordered list of explicit [ops].
 * Resetting an override simply deletes its entry from [ops] without diffing snapshots at save time.
 */
@Serializable
class ScenePrefab private constructor(
    val base: String? = null,
    val ops: List<PrefabOp> = emptyList(),
    @Transient
    internal val pending: Boolean = false,
) {
    fun withBase(base: String?): ScenePrefab =
        ScenePrefab(base?.takeIf(String::isNotBlank), ops, pending)

    fun withOps(ops: List<PrefabOp>): ScenePrefab =
        ScenePrefab(base, ops.toList(), pending)

    fun withOp(op: PrefabOp): ScenePrefab =
        ScenePrefab(base, ops + op, pending)

    fun withoutOp(index: Int): ScenePrefab =
        if (index !in ops.indices) this
        else ScenePrefab(base, ops.filterIndexed { i, _ -> i != index }, pending)

    fun write(output: OutputStream) {
        val tag = NBTFormat.serialize(serializer(), this)
        if (tag is CompoundTag) {
            if (base == null) tag.remove("base")
        }
        val text = SnbtPrinterTagVisitor("  ", 0, ArrayList()).visit(tag) + "\n"
        output.write(text.toByteArray(Charsets.UTF_8))
    }

    fun applyTo(owner: SceneObject) = applyTo(owner, syncOnly = false)

    internal fun independentCopy(side: LogicalSide): ScenePrefab {
        if (base == null) return this
        val evaluated = ScenePrefabs.evaluate(this, side = side)
        require(!evaluated.pending) { "Prefab '$base' is still loading" }
        require(evaluated.diagnostics.isEmpty()) { evaluated.diagnostics.joinToString { it.message } }
        return Scene(SceneContext.data(side)).use { scene ->
            val root = scene.create("copy")
            root.setMountSource(SceneSource(base))
            PrefabEvaluator.mount(root, evaluated)
            root.unpackSceneSource()
            val placement = buildList {
                evaluated.root.pose?.let { add(PrefabOp.SetPose(emptyList(), it)) }
                evaluated.root.enabled?.let { add(PrefabOp.SetEnabled(emptyList(), it)) }
            }
            val contents = capture(root)
            contents.withOps(placement + contents.ops)
        }
    }

    internal fun insertion(owner: SceneObject, preferredName: String): SceneEdit.Branch {
        val id = UUID.randomUUID()
        var name = preferredName
        var suffix = 2
        while (owner.children.any { it.name == name }) name = "$preferredName (${suffix++})"
        val branch = Scene(SceneContext.data(owner.scene.context.side)).use { scene ->
            val root = scene.create(name, id)
            applyTo(root)
            SceneTreeData.writeNode(root, syncOnly = false)
        }
        return SceneEdit.Branch(owner.address, id, null, branch)
    }

    internal fun applyTo(owner: SceneObject, syncOnly: Boolean, preserveIds: Boolean = false) {
        if (preserveIds && base != null) {
            PrefabEvaluator.mountForEditing(owner, this)
            return
        }
        val previousSource = owner.sceneSource
        val previousSyncOnly = owner.deferredSyncOnly
        val previousDeferredOverrides = owner.unresolvedOverrides?.copy()
        if (base != null && owner.sceneSource?.location != base) {
            owner.deferredSyncOnly = syncOnly
            owner.setSceneSource(SceneSource(base))
        }
        try {
            val shouldRemapSelf = !preserveIds && base == null
            Application(
                anchor = owner.address,
                scene = owner.scene,
                syncOnly = syncOnly,
                preserveIds = preserveIds,
                remapSelf = shouldRemapSelf,
            ).applyOps(owner, ops)
        } catch (failure: Exception) {
            if (base != null && owner.sceneSource != previousSource) {
                owner.unresolvedOverrides = previousDeferredOverrides
                owner.deferredSyncOnly = previousSyncOnly
                owner.setSceneSource(previousSource)
            }
            throw failure
        }
    }

    companion object {
        const val EXTENSION = ".prefab"

        fun empty(): ScenePrefab = ScenePrefab()

        fun of(base: String? = null, ops: List<PrefabOp> = emptyList()): ScenePrefab =
            ScenePrefab(base?.takeIf(String::isNotBlank), ops.toList())

        internal fun pendingModel(ops: List<PrefabOp>): ScenePrefab =
            ScenePrefab(base = null, ops = ops, pending = true)

        internal fun isBinaryNbt(bytes: ByteArray): Boolean =
            bytes.firstOrNull() == Tag.TAG_COMPOUND && bytes.getOrNull(1) == 0.toByte()

        fun read(input: InputStream): ScenePrefab {
            val bytes = input.readBytes()
            val tag = if (isBinaryNbt(bytes)) {
                DataInputStream(bytes.inputStream()).use(NbtIo::read)
            } else {
                TagParser.parseTag(bytes.decodeToString().removePrefix("\uFEFF"))
            }
            return readTag(tag)
        }

        internal fun readTag(tag: CompoundTag): ScenePrefab {
            if (!tag.contains("ops") && tag.contains("contents", Tag.TAG_COMPOUND.toInt())) {
                return fromLegacyCompound(tag)
            }
            return NBTFormat.deserialize(serializer(), tag)
        }

        fun capture(owner: SceneObject): ScenePrefab {
            check(!owner.isRemoved && !owner.scene.isClosed) { "Cannot capture a removed scene object" }
            val baseLocation = owner.sceneSource?.location
            val ops = ArrayList<PrefabOp>()
            captureNode(owner, emptyList(), isRoot = true, ops)
            return ScenePrefab(baseLocation, PrefabOpEditor.normalizeInternalAddresses(owner, ops))
        }

        internal fun insert(parent: SceneObject, id: UUID, data: CompoundTag, syncOnly: Boolean) {
            val name = data.getString("name")
            requireUniqueName(parent.children, name)
            require(parent.scene.resolve(SceneAddress(id)) == null) { "Duplicate scene object ID $id" }
            val rootSource = SceneTreeData.readSource(data)
            val ops = ArrayList<PrefabOp>()
            ops += if (rootSource != null) {
                PrefabOp.MountPrefab(
                    parent = emptyList(),
                    name = name,
                    prefab = rootSource.location,
                    pose = data.get("pose") as? CompoundTag,
                    enabled = !data.contains("enabled") || data.getBoolean("enabled"),
                    id = id,
                )
            } else {
                PrefabOp.AddNode(
                    parent = emptyList(),
                    name = name,
                    pose = data.get("pose") as? CompoundTag,
                    enabled = !data.contains("enabled") || data.getBoolean("enabled"),
                    id = id,
                )
            }
            val rootSegment = ScenePathSegment(name, 1)
            collectOpsFromTag(listOf(rootSegment), data, ops, includePlacement = false)
            Application(
                anchor = SceneAddress(id),
                scene = parent.scene,
                syncOnly = syncOnly,
                preserveIds = true,
                remapSelf = rootSource == null,
                branchId = id,
            ).applyOps(parent, ops, createdRootPath = listOf(rootSegment))
        }

        private fun captureNode(
            node: SceneObject,
            path: List<ScenePathSegment>,
            isRoot: Boolean,
            ops: MutableList<PrefabOp>,
        ) {
            if (!isRoot && !node.isPersistent) return
            if (node.createdId != null) {
                if (!isRoot) {
                    val poseTag = SceneTreeData.writePose(node.persistedPose)
                    val childSource = node.sceneSource
                    ops += if (childSource != null) {
                        PrefabOp.MountPrefab(
                            parent = path.dropLast(1),
                            name = node.name,
                            prefab = childSource.location,
                            pose = poseTag,
                            enabled = node.persistedNodeEnabled,
                            id = checkNotNull(node.createdId),
                        )
                    } else {
                        PrefabOp.AddNode(
                            parent = path.dropLast(1),
                            name = node.name,
                            pose = poseTag,
                            enabled = node.persistedNodeEnabled,
                            id = checkNotNull(node.createdId),
                        )
                    }
                }
                if (node.sceneSource != null && !node.sourceReady) {
                    node.pendingSourceOps?.mapTo(ops) { PrefabOpEditor.replacePathPrefix(it, emptyList(), path) }
                }
                for (removedId in node.removedDefaults.orEmpty()) {
                    ops += PrefabOp.RemoveComponent(path, removedId)
                }
                for ((id, value) in node.persistedComponents()) {
                    if (node.isUnchangedDefault(id, value)) continue
                    SceneComponentData.encode(value, node.persistedComponentEnabled(id), syncOnly = false)?.let { encoded ->
                        ops += PrefabOp.SetComponent(path, id, encoded)
                    }
                }
                for (child in node.children) {
                    if (!child.isPersistent) continue
                    val childPath = path + segmentOf(child)
                    captureNode(child, childPath, isRoot = false, ops)
                }
                return
            }

            // Imported node override
            node.importedRestTransform?.let { pose ->
                ops += PrefabOp.SetPose(path, SceneTreeData.writePose(pose))
            }
            if (node.persistedNodeEnabled != node.defaultEnabled) {
                ops += PrefabOp.SetEnabled(path, node.persistedNodeEnabled)
            }
            if (!node.sourceManagedSources && node.sceneSource != null) {
                ops += PrefabOp.SetSource(path, node.sceneSource?.location)
            }
            for (removedId in node.removedDefaults.orEmpty()) {
                ops += PrefabOp.RemoveComponent(path, removedId)
            }
            for ((id, value) in node.persistedComponents()) {
                if (node.isUnchangedDefault(id, value)) continue
                SceneComponentData.encode(value, node.persistedComponentEnabled(id), syncOnly = false)?.let { encoded ->
                    ops += PrefabOp.SetComponent(path, id, encoded)
                }
            }
            for (child in node.children) {
                if (!child.isPersistent) continue
                captureNode(child, path + segmentOf(child), isRoot = false, ops)
            }
        }

        private fun segmentOf(node: SceneObject): ScenePathSegment =
            if (node.createdId != null) ScenePathSegment(node.name, 1)
            else ScenePathSegment(node.name, checkNotNull(node.importedOccurrence))

        private fun fromLegacyCompound(tag: CompoundTag): ScenePrefab {
            val contents = tag.getCompound("contents")
            val legacyBases = SceneTreeData.readLegacyBases(tag)
            val rootSource = legacyBases.firstOrNull() ?: SceneTreeData.readSource(contents)
            val ops = ArrayList<PrefabOp>()
            collectOpsFromTag(emptyList(), contents, ops, includePlacement = false)
            return ScenePrefab(rootSource?.location, ops)
        }

        internal fun collectOpsFromTag(
            path: List<ScenePathSegment>,
            nodeTag: CompoundTag,
            ops: MutableList<PrefabOp>,
            includePlacement: Boolean,
        ) {
            if (includePlacement) {
                (nodeTag.get("pose") as? CompoundTag)?.let { poseTag ->
                    ops += PrefabOp.SetPose(path, poseTag.copy())
                }
                if (nodeTag.contains("enabled")) {
                    ops += PrefabOp.SetEnabled(path, nodeTag.getBoolean("enabled"))
                }
                SceneTreeData.readSource(nodeTag)?.let { source ->
                    ops += PrefabOp.SetSource(path, source.location)
                }
            }
            val removed = nodeTag.getList("removedComponents", Tag.TAG_STRING.toInt())
            for (i in 0 until removed.size) {
                val id = runCatching { UUID.fromString(removed.getString(i)) }.getOrNull() ?: continue
                ops += PrefabOp.RemoveComponent(path, id)
            }
            (nodeTag.get("components") as? CompoundTag)?.let { components ->
                for (key in components.allKeys) {
                    val id = runCatching { UUID.fromString(key) }.getOrNull() ?: continue
                    val entry = components.getCompound(key)
                    ops += PrefabOp.SetComponent(path, id, entry.copy())
                }
            }
            val children = nodeTag.getList("children", Tag.TAG_COMPOUND.toInt())
            for (i in 0 until children.size) {
                val childTag = children.getCompound(i)
                val childName = childTag.getString("name")
                if (childName.isBlank() || !childTag.hasUUID("id")) continue
                val childId = childTag.getUUID("id")
                val childSource = SceneTreeData.readSource(childTag)
                val pose = childTag.get("pose") as? CompoundTag
                val enabled = !childTag.contains("enabled") || childTag.getBoolean("enabled")
                ops += if (childSource != null) {
                    PrefabOp.MountPrefab(path, childName, childSource.location, pose, enabled, childId)
                } else {
                    PrefabOp.AddNode(path, childName, pose, enabled, childId)
                }
                collectOpsFromTag(path + ScenePathSegment(childName, 1), childTag, ops, includePlacement = false)
            }
            val overrides = nodeTag.getList("overrides", Tag.TAG_COMPOUND.toInt())
            for (i in 0 until overrides.size) {
                val overrideTag = overrides.getCompound(i)
                val subPath = overrideTag.get("path")?.let { raw ->
                    runCatching { NBTFormat.deserialize(SceneTreeData.importedPathSerializer, raw) }.getOrNull()
                }?.takeIf { it.isNotEmpty() } ?: continue
                collectOpsFromTag(path + subPath, overrideTag, ops, includePlacement = true)
            }
        }
    }

    private class Application(
        private val anchor: SceneAddress,
        private val scene: Scene,
        private val syncOnly: Boolean,
        private val preserveIds: Boolean,
        private val remapSelf: Boolean = false,
        branchId: UUID? = null,
    ) {
        private val prefix = buildString {
            append(anchor.instanceId)
            for ((name, occurrence) in anchor.importedPath) append('/').append(name.length).append(':').append(name)
                .append(':').append(occurrence)
        }
        private val ids = HashSet<UUID>().apply { branchId?.let(::add) }

        fun applyOps(
            owner: SceneObject,
            ops: List<PrefabOp>,
            createdRootPath: List<ScenePathSegment>? = null,
        ) {
            val childIdsByPath = HashMap<List<ScenePathSegment>, UUID>()
            val nodesByPath = HashMap<List<ScenePathSegment>, SceneObject>()
            val newNodePaths = HashSet<List<ScenePathSegment>>()
            if (createdRootPath == null) {
                nodesByPath[emptyList()] = owner
            } else {
                // First op creates the branch root under `owner`.
                nodesByPath[emptyList()] = owner
            }

            // First validate & allocate IDs for AddNode / MountPrefab before mutating scene, matching atomic semantics.
            val seenIds = HashSet<UUID>()
            for (op in ops) {
                val opId = when (op) {
                    is PrefabOp.AddNode -> op.id
                    is PrefabOp.MountPrefab -> op.id
                    else -> continue
                }
                require(seenIds.add(opId)) { "Duplicate prefab object ID $opId" }
                if (opId != anchor.instanceId) require(ids.add(opId) || preserveIds) { "Duplicate prefab object ID $opId" }
                val opPath = (if (op is PrefabOp.AddNode) op.parent else (op as PrefabOp.MountPrefab).parent)
                val opName = if (op is PrefabOp.AddNode) op.name else (op as PrefabOp.MountPrefab).name
                val fullPath = opPath + ScenePathSegment(opName, 1)
                val mappedId = if (preserveIds) opId else {
                    val parentNode = nodesByPath[opPath] ?: owner.resolveRelative(opPath)
                    val existing = scene.resolve(SceneAddress(opId))?.takeIf { parentNode != null && it.parent === parentNode }
                    existing?.createdId ?: instanceId(opId)
                }
                childIdsByPath[fullPath] = mappedId
                newNodePaths += fullPath
            }

            val rollback = ArrayDeque<() -> Unit>()
            val pendingComponentWrites = ArrayList<Triple<SceneObject, UUID, SceneComponentData.Value>>()
            val pendingActivations = ArrayList<SceneObject>()
            val attemptedSourceMounts = Collections.newSetFromMap(IdentityHashMap<SceneObject, Boolean>())

            fun resolveAndMount(start: SceneObject, rel: List<ScenePathSegment>): SceneObject? {
                var current = start
                for (segment in rel) {
                    if (current.sceneSource != null && !current.sourceReady && attemptedSourceMounts.add(current)) {
                        current.mountSceneSource()
                    }
                    current = current.resolveChild(segment) ?: return null
                }
                return current
            }

            fun lookupTarget(path: List<ScenePathSegment>): SceneObject? {
                nodesByPath[path]?.let { return it }
                if (createdRootPath != null) {
                    if (path.size < createdRootPath.size) return null
                    val branchRoot = nodesByPath[createdRootPath] ?: return null
                    val rel = path.subList(createdRootPath.size, path.size)
                    return resolveAndMount(branchRoot, rel)?.also { nodesByPath[path] = it }
                }
                return resolveAndMount(owner, path)?.also { nodesByPath[path] = it }
            }

            try {
                for (op in ops) {
                    when (op) {
                        is PrefabOp.AddNode, is PrefabOp.MountPrefab -> {
                            val isMount = op is PrefabOp.MountPrefab
                            val parentPath = if (op is PrefabOp.AddNode) op.parent else (op as PrefabOp.MountPrefab).parent
                            val name = if (op is PrefabOp.AddNode) op.name else (op as PrefabOp.MountPrefab).name
                            val poseTag = if (op is PrefabOp.AddNode) op.pose else (op as PrefabOp.MountPrefab).pose
                            val enabled = if (op is PrefabOp.AddNode) op.enabled else (op as PrefabOp.MountPrefab).enabled
                            require(name.isNotBlank()) { "Invalid or blank prefab node name '$name'" }
                            val parentNode = requireNotNull(lookupTarget(parentPath)) {
                                "Cannot resolve parent $parentPath for prefab node '$name'"
                            }
                            val fullPath = parentPath + ScenePathSegment(name, 1)
                            val targetId = checkNotNull(childIdsByPath[fullPath])
                            val existing = scene.resolve(SceneAddress(targetId))
                            if (existing != null) {
                                require(existing.parent === parentNode) { "Prefab object $targetId has another parent" }
                            }
                            require(parentNode.children.none { it !== existing && it.name == name }) {
                                "Prefab name '$name' conflicts with an existing child"
                            }
                            val node = existing ?: parentNode.create(name, targetId).also { created ->
                                rollback.addFirst(created::remove)
                            }
                            if (node.name != name) {
                                val prevName = node.name
                                rollback.addFirst { node.rename(prevName) }
                                node.rename(name)
                            }
                            poseTag?.let { raw ->
                                val pose = requireNotNull(SceneTreeData.readPose(raw)) { "Invalid prefab pose" }
                                val prevPose = TrsTransformF().set(node.localTransform)
                                rollback.addFirst { node.localTransform.set(prevPose) }
                                node.localTransform.set(pose)
                            }
                            if (node.enabled != enabled) {
                                if (enabled) pendingActivations += node
                                else {
                                    rollback.addFirst { node.setEnabled(true) }
                                    node.setEnabled(false)
                                }
                            }
                            if (isMount) {
                                val nextSource = SceneSource(op.prefab)
                                if (node.sceneSource != nextSource) {
                                    val prevSource = node.sceneSource
                                    val prevSyncOnly = node.deferredSyncOnly
                                    rollback.addFirst {
                                        node.deferredSyncOnly = prevSyncOnly
                                        node.setSceneSource(prevSource)
                                    }
                                    node.deferredSyncOnly = syncOnly
                                    node.setSceneSource(nextSource)
                                }
                            }
                            nodesByPath[fullPath] = node
                        }

                        is PrefabOp.SetPose -> {
                            val node = lookupTarget(op.path)
                            if (node == null) {
                                if (owner.sceneSource != null && !owner.sourceReady) continue
                                if (owner.sceneSource != null) {
                                    HollowEngine.LOGGER.warn("Dropping SetPose for missing node {} under '{}'", op.path, owner.name)
                                    continue
                                }
                                requireNotNull(node) { "Cannot resolve prefab override ${op.path} under ${owner.address}" }
                            }
                            val pose = requireNotNull(SceneTreeData.readPose(op.pose)) { "Invalid prefab pose" }
                            val prevTransform = TrsTransformF().set(node.localTransform)
                            val prevRest = node.importedRestTransform
                            rollback.addFirst {
                                if (node.createdId == null) node.setImportedRestTransform(prevRest)
                                node.localTransform.set(prevTransform)
                            }
                            if (node.createdId == null) node.setImportedRestTransform(pose)
                            else node.localTransform.set(pose)
                        }

                        is PrefabOp.SetEnabled -> {
                            val node = lookupTarget(op.path)
                            if (node == null) {
                                if (owner.sceneSource != null && !owner.sourceReady) continue
                                if (owner.sceneSource != null) {
                                    HollowEngine.LOGGER.warn("Dropping SetEnabled for missing node {} under '{}'", op.path, owner.name)
                                    continue
                                }
                                requireNotNull(node) { "Cannot resolve prefab override ${op.path} under ${owner.address}" }
                            }
                            if (node.enabled != op.enabled) {
                                if (op.enabled) pendingActivations += node
                                else {
                                    rollback.addFirst { node.setEnabled(true) }
                                    node.setEnabled(false)
                                }
                            }
                        }

                        is PrefabOp.SetComponent -> {
                            val node = lookupTarget(op.path)
                            if (node == null) {
                                if (owner.sceneSource != null && !owner.sourceReady) continue
                                if (owner.sceneSource != null) {
                                    HollowEngine.LOGGER.warn("Dropping SetComponent for missing node {} under '{}'", op.path, owner.name)
                                    continue
                                }
                                requireNotNull(node) { "Cannot resolve prefab override ${op.path} under ${owner.address}" }
                            }
                            val entryTag = if (remapSelf) {
                                val remappedCopy = op.component.copy()
                                val baseAnchor = if (createdRootPath != null) SceneAddress(checkNotNull(childIdsByPath[createdRootPath])) else anchor
                                val adjustedIds = if (createdRootPath != null) {
                                    childIdsByPath.mapKeys { (k, _) ->
                                        if (k.size >= createdRootPath.size) k.subList(createdRootPath.size, k.size) else k
                                    }
                                } else {
                                    childIdsByPath
                                }
                                PrefabOpEditor.remapSelfAddresses(remappedCopy, baseAnchor, adjustedIds)
                                remappedCopy
                            } else {
                                op.component
                            }
                            val value = SceneComponentData.readPrefab(entryTag)
                            SceneComponentData.validatePrefab(node, op.id, value)
                            if (syncOnly) require(SceneComponentData.synced(value.data)) {
                                "Component cannot be edited over the network"
                            }
                            pendingComponentWrites += Triple(node, op.id, value)
                        }

                        is PrefabOp.RemoveComponent -> {
                            val node = lookupTarget(op.path) ?: continue
                            val prev = node.component(op.id)?.let { SceneComponentData.Value(it, node.componentEnabled(op.id)) }
                            val wasRemovedDefault = node.removedDefaults?.contains(op.id) == true
                            rollback.addFirst {
                                if (prev != null) SceneComponentData.put(node, op.id, prev)
                                if (!wasRemovedDefault) {
                                    node.removedDefaults?.let { set ->
                                        if (set.remove(op.id) && set.isEmpty()) node.removedDefaults = null
                                    }
                                }
                            }
                            node.detach(op.id)
                        }

                        is PrefabOp.SetSource -> {
                            val node = lookupTarget(op.path)
                            if (node == null) {
                                if (owner.sceneSource != null && !owner.sourceReady) continue
                                if (owner.sceneSource != null) {
                                    HollowEngine.LOGGER.warn("Dropping SetSource for missing node {} under '{}'", op.path, owner.name)
                                    continue
                                }
                                requireNotNull(node) { "Cannot resolve prefab override ${op.path} under ${owner.address}" }
                            }
                            if (!node.isSynthetic) {
                                val nextSource = op.source?.takeIf(String::isNotBlank)?.let(::SceneSource)
                                if (nextSource != null && node.hasSourceCycle(nextSource)) continue
                                if (node.sceneSource != nextSource) {
                                    val prevSource = node.sceneSource
                                    val prevSyncOnly = node.deferredSyncOnly
                                    rollback.addFirst {
                                        node.deferredSyncOnly = prevSyncOnly
                                        node.setSceneSource(prevSource)
                                    }
                                    node.deferredSyncOnly = syncOnly
                                    node.setSceneSource(nextSource)
                                }
                            }
                        }
                    }
                }

                for ((node, id, value) in pendingComponentWrites) {
                    val previous = node.component(id)?.let { SceneComponentData.Value(it, node.componentEnabled(id)) }
                    rollback.addFirst {
                        if (previous == null) node.detach(id) else SceneComponentData.put(node, id, previous)
                    }
                    SceneComponentData.put(node, id, value)
                }
                for (node in pendingActivations) {
                    rollback.addFirst { node.setEnabled(false) }
                    node.setEnabled(true)
                }
            } catch (failure: Exception) {
                for (undo in rollback) {
                    try {
                        undo()
                    } catch (cleanup: Exception) {
                        if (cleanup !== failure) failure.addSuppressed(cleanup)
                    }
                }
                throw failure
            }
        }

        private fun instanceId(sourceId: UUID): UUID =
            UUID.nameUUIDFromBytes("$prefix/$sourceId".encodeToByteArray())
    }
}
