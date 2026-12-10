package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.ByteTag
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.Tag
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.utils.nbt.NbtFormatNull
import java.util.UUID

/** Rewrites internal [SceneAddress] and [SceneAddress.SELF] references across authored subtrees and copies. */
internal object SceneAddressRewriter {
    fun relativePath(root: SceneObject, node: SceneObject): List<ScenePathSegment> {
        val segments = ArrayList<ScenePathSegment>()
        var current: SceneObject? = node
        while (current != null && current !== root) {
            if (!current.isSynthetic) {
                val occ = current.importedOccurrence ?: 1
                segments += ScenePathSegment(current.name, occ)
            }
            current = current.physicalParent
        }
        require(current === root) { "Node '${node.name}' is outside prefab root '${root.name}'" }
        return segments.asReversed()
    }

    fun normalizeInternalAddresses(root: SceneObject, ops: List<PrefabOp>): List<PrefabOp> {
        val authoredPaths = collectAuthoredPaths(root, includeNestedSourceRoots = false)
        if (authoredPaths.isEmpty()) return ops
        return ops.map { op ->
            if (op !is PrefabOp.SetComponent) return@map op
            val componentCopy = op.component.copy()
            val ownerNode = root.resolveRelative(op.path)
            val useNestedScope = ownerNode != null && ownerNode !== root && ownerNode.enclosingSourceRoot() !== root
            val map = if (useNestedScope) {
                collectAuthoredPaths(ownerNode.enclosingSourceRoot(), includeNestedSourceRoots = true)
            } else {
                authoredPaths
            }
            rewriteAddresses(componentCopy.get("data")) { addressTag, instanceId, path ->
                val prefix = map[instanceId] ?: return@rewriteAddresses
                setAddressTag(addressTag, SceneAddress.SELF, prefix + path)
            }
            op.copy(component = componentCopy)
        }
    }

    fun remapSelfAddresses(
        data: CompoundTag,
        targetAddress: SceneAddress,
        childIdsByPath: Map<List<ScenePathSegment>, UUID>,
    ) {
        rewriteAddresses(data) { addressTag, instanceId, path ->
            if (instanceId != SceneAddress.SELF) return@rewriteAddresses
            val remapped = resolveRemappedTarget(targetAddress, path, childIdsByPath)
            setAddressTag(addressTag, remapped.instanceId, remapped.importedPath)
        }
    }

    fun remapAddressInstance(tag: CompoundTag, from: UUID, to: UUID) {
        if (from == to) return
        rewriteAddresses(tag) { addressTag, instanceId, path ->
            if (instanceId == from) setAddressTag(addressTag, to, path)
        }
    }

    private fun collectAuthoredPaths(
        root: SceneObject,
        includeNestedSourceRoots: Boolean,
    ): Map<UUID, List<ScenePathSegment>> {
        val result = HashMap<UUID, List<ScenePathSegment>>()
        root.createdId?.let { result[it] = emptyList() }
        fun walk(node: SceneObject, prefix: List<ScenePathSegment>) {
            for (child in node.children) {
                if (!child.isPersistent) continue
                val id = child.createdId
                if (id != null) {
                    val path = prefix + ScenePathSegment(child.name, 1)
                    result[id] = path
                    if (child.sceneSource == null || includeNestedSourceRoots) walk(child, path)
                } else {
                    val occ = child.importedOccurrence ?: continue
                    walk(child, prefix + ScenePathSegment(child.name, occ))
                }
            }
        }
        walk(root, emptyList())
        return result
    }

    private fun resolveRemappedTarget(
        targetAddress: SceneAddress,
        relativePath: List<ScenePathSegment>,
        childIdsByPath: Map<List<ScenePathSegment>, UUID>,
    ): SceneAddress {
        for (len in relativePath.size downTo 1) {
            val prefix = relativePath.subList(0, len)
            val createdId = childIdsByPath[prefix]
            if (createdId != null) {
                return SceneAddress(createdId, relativePath.subList(len, relativePath.size))
            }
        }
        return SceneAddress(targetAddress.instanceId, targetAddress.importedPath + relativePath)
    }

    private fun rewriteAddresses(
        tag: Tag?,
        transform: (addressTag: CompoundTag, instanceId: UUID, importedPath: List<ScenePathSegment>) -> Unit,
    ) {
        when (tag) {
            is CompoundTag -> {
                readAddressTag(tag)?.let { (instanceId, path) ->
                    transform(tag, instanceId, path)
                    return
                }
                for (key in tag.allKeys) rewriteAddresses(tag.get(key), transform)
            }

            is ListTag -> {
                for (i in 0 until tag.size) rewriteAddresses(tag.get(i), transform)
            }
        }
    }

    private fun readAddressTag(tag: CompoundTag): Pair<UUID, List<ScenePathSegment>>? {
        if (!tag.contains("instanceId", Tag.TAG_COMPOUND.toInt())) return null
        if (!tag.allKeys.all { it == "instanceId" || it == "importedPath" || it == "owner" }) return null
        val ownerTag = tag.get("owner")
        if (ownerTag != null && (ownerTag !is ByteTag || ownerTag.asByte != NbtFormatNull)) return null
        val uuidTag = tag.getCompound("instanceId")
        if (uuidTag.allKeys.size != 2 || !uuidTag.contains("most", Tag.TAG_LONG.toInt()) || !uuidTag.contains(
                "least",
                Tag.TAG_LONG.toInt(),
            )
        ) return null
        val instanceId = UUID(uuidTag.getLong("most"), uuidTag.getLong("least"))
        val path = tag.get("importedPath")?.let { raw ->
            runCatching { NBTFormat.deserialize(SceneTreeData.importedPathSerializer, raw) }.getOrNull()
        }.orEmpty()
        return instanceId to path
    }

    private fun setAddressTag(tag: CompoundTag, instanceId: UUID, path: List<ScenePathSegment>) {
        tag.put("instanceId", CompoundTag().apply {
            putLong("most", instanceId.mostSignificantBits)
            putLong("least", instanceId.leastSignificantBits)
        })
        tag.put("importedPath", NBTFormat.serialize(SceneTreeData.importedPathSerializer, path))
    }
}
