package ru.hollowhorizon.hollowengine.common.scene.migration

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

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
