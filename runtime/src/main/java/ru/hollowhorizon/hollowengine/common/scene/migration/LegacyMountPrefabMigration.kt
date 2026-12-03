package ru.hollowhorizon.hollowengine.common.scene.migration

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag

/**
 * Legacy `mount_prefab` -> `add_node` schema upgrades for `.prefab`, scene data, and `.anim` files.
 */
internal fun CompoundTag.upgradeLegacyMount(): CompoundTag? {
    val mount = get("mount_prefab") as? CompoundTag ?: return null
    val params = CompoundTag()
    for (key in mount.allKeys) params.put(if (key == "prefab") "source" else key, checkNotNull(mount[key]))
    return CompoundTag().apply { put("add_node", params) }
}

internal fun ListTag.upgradeLegacyMounts(): ListTag? {
    var upgraded: ListTag? = null
    for (index in indices) {
        val entry = this[index]
        val mount = (entry as? CompoundTag)?.upgradeLegacyMount()
        if (mount != null && upgraded == null) {
            upgraded = ListTag()
            for (previous in 0 until index) upgraded.add(this[previous])
        }
        upgraded?.add(mount ?: entry)
    }
    return upgraded
}

internal fun JsonObject.upgradeLegacyMountJson(): JsonObject? {
    val type = (this["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
    if (type != "mount_prefab") return null
    return buildJsonObject {
        put("type", "add_node")
        for ((key, value) in entries) {
            if (key == "type") continue
            put(if (key == "prefab") "source" else key, value)
        }
    }
}
