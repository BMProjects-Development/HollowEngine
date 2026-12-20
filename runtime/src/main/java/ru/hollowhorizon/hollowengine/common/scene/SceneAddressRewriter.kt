package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.ByteTag
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.StringTag
import net.minecraft.nbt.Tag
import ru.hollowhorizon.hollowengine.common.utils.nbt.NbtFormatNull
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat

/** Rewrites internal [SceneAddress] and relative references across authored subtrees and copies. */
internal object SceneAddressRewriter {
    fun relativePath(root: SceneObject, node: SceneObject): List<String> {
        val segments = ArrayList<String>()
        var current: SceneObject? = node
        while (current != null && current !== root) {
            if (!current.isSynthetic) segments += current.name
            current = current.physicalParent
        }
        require(current === root) { "Node '${node.name}' is outside prefab root '${root.name}'" }
        return segments.asReversed()
    }

    /** Projects references in a private component payload, including references between actors. */
    fun remapBindings(tag: CompoundTag, transform: (SceneAddress) -> SceneAddress) {
        rewriteAddresses(tag, includeExternal = true) { data, _, _ ->
            val old = NBTFormat.deserialize(SceneAddress.serializer(), data)
            val next = transform(old)
            if (next != old) {
                val encoded = NBTFormat.serialize(SceneAddress.serializer(), next) as CompoundTag
                data.remove("owner")
                data.remove("isScene")
                data.merge(encoded)
            }
        }
    }

    /** Visits only local references, leaving external owners and unknown payloads intact. */
    fun remapLocal(tag: CompoundTag, transform: (SceneAddress) -> SceneAddress?) {
        rewriteAddresses(tag) { addressTag, path, relative ->
            val old = SceneAddress(path, relative = relative)
            val next = transform(old)
            if (next != null && next != old) setAddressTag(addressTag, next.path, next.relative)
        }
    }

    fun normalizeInternalAddresses(root: SceneObject, ops: List<PrefabOp>): List<PrefabOp> {
        val rootPrefix = root.address.path
        return ops.map { op ->
            if (op !is PrefabOp.SetComponent) return@map op
            val componentCopy = op.component.copy()
            val ownerNode = root.resolveRelative(op.path)
            val scopePrefix = if (ownerNode != null && ownerNode !== root && ownerNode.enclosingSourceRoot() !== root) {
                ownerNode.enclosingSourceRoot().address.path
            } else {
                rootPrefix
            }
            rewriteAddresses(componentCopy.get("data")) { addressTag, path, relative ->
                if (!relative && startsWith(path, scopePrefix)) {
                    setAddressTag(addressTag, path.subList(scopePrefix.size, path.size), relative = true)
                }
            }
            op.copy(component = componentCopy)
        }
    }

    fun remapSelfAddresses(data: CompoundTag, targetAddress: SceneAddress) {
        rewriteAddresses(data) { addressTag, path, relative ->
            if (relative) {
                setAddressTag(addressTag, targetAddress.path + path, relative = targetAddress.relative)
            }
        }
    }

    fun remapAddressPrefix(tag: CompoundTag, fromPrefix: List<String>, toPrefix: List<String>) {
        if (fromPrefix == toPrefix) return
        rewriteAddresses(tag) { addressTag, path, relative ->
            if (!relative && startsWith(path, fromPrefix)) {
                setAddressTag(addressTag, toPrefix + path.subList(fromPrefix.size, path.size), relative = false)
            }
        }
    }

    private fun startsWith(path: List<String>, prefix: List<String>): Boolean =
        path.size >= prefix.size && path.subList(0, prefix.size) == prefix

    private fun rewriteAddresses(
        tag: Tag?,
        includeExternal: Boolean = false,
        transform: (addressTag: CompoundTag, path: List<String>, relative: Boolean) -> Unit,
    ) {
        when (tag) {
            is CompoundTag -> {
                readAddressTag(tag, includeExternal)?.let { (path, relative) ->
                    transform(tag, path, relative)
                    return
                }
                for (key in tag.allKeys) rewriteAddresses(tag.get(key), includeExternal, transform)
            }

            is ListTag -> {
                for (i in tag.indices) rewriteAddresses(tag[i], includeExternal, transform)
            }
        }
    }

    private fun readAddressTag(tag: CompoundTag, includeExternal: Boolean): Pair<List<String>, Boolean>? {
        if (!tag.contains("path", Tag.TAG_LIST.toInt())) return null
        if (!tag.contains("relative", Tag.TAG_BYTE.toInt())) return null
        if (!tag.allKeys.all { it == "path" || it == "relative" || it == "owner" || it == "isScene" }) return null
        if (!includeExternal && tag.getBoolean("isScene")) return null
        val ownerTag = tag.get("owner")
        if (!includeExternal && ownerTag != null && (ownerTag !is ByteTag || ownerTag.asByte != NbtFormatNull)) return null
        val list = tag.get("path") as? ListTag ?: return null
        val path = ArrayList<String>(list.size)
        for (i in list.indices) {
            val item = list[i] as? StringTag ?: return null
            path += item.asString
        }
        return path to tag.getBoolean("relative")
    }

    private fun setAddressTag(tag: CompoundTag, path: List<String>, relative: Boolean) {
        val list = ListTag()
        for (segment in path) list.add(StringTag.valueOf(segment))
        tag.put("path", list)
        tag.putBoolean("relative", relative)
    }
}
