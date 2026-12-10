package ru.hollowhorizon.hollowengine.common.animation.migration

import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.*
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.TagParser
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.models.SharedAssets
import ru.hollowhorizon.hollowengine.common.scene.PrefabOp
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.ScenePathSegment
import ru.hollowhorizon.hollowengine.common.scene.migration.upgradeLegacyMountJson
import java.util.*

/**
 * Isolated legacy loader for JSON `.anim` and `.montage` files predating binary NBT storage.
 * Kept in `common.animation.migration` so it can be removed cleanly in a future version.
 */
internal object LegacyAnimationMigration {
    const val LEGACY_SUFFIX = ".montage"

    private val legacyMontageAssets = SharedAssets("montage") { readLegacyJson(it.readBytes()) }

    fun loadLegacyMontage(id: String, client: Boolean): AnimationAsset? =
        legacyLocationOf(id)?.let { legacyMontageAssets.of(it, client) }

    fun readLegacyJson(bytes: ByteArray): AnimationAsset = readLegacyJson(bytes.decodeToString())

    fun readLegacyJson(text: String): AnimationAsset {
        if (text.isBlank()) return AnimationAsset.EMPTY
        val json = AnimationFormat.legacyJson
        val root = json.parseToJsonElement(text) as? JsonObject
            ?: throw SerializationException("Expected JSON object for legacy animation")
        val upgraded = upgradeLegacyMontageObject(json, root)
        val sceneOps = (upgraded["sceneOps"] as? JsonArray)?.map { element ->
            decodeLegacySceneOp(json, element)
        } ?: emptyList()
        val withoutSceneOps = if ("sceneOps" in upgraded) {
            JsonObject(upgraded.filterKeys { it != "sceneOps" })
        } else {
            upgraded
        }
        val base = json.decodeFromJsonElement(AnimationAsset.serializer(), withoutSceneOps)
        return if (sceneOps.isEmpty()) base else base.copy(sceneOps = sceneOps)
    }

    private fun legacyLocationOf(id: String): ResourceLocation? {
        val normalized = if ('#' in id) {
            CompanionMeta.expandHashReference(id, AnimationAssets.SUFFIX, LEGACY_SUFFIX) ?: return null
        } else id
        val location = ResourceLocation.tryParse(normalized) ?: return null
        return when {
            location.path.endsWith(LEGACY_SUFFIX) -> location
            location.path.endsWith(AnimationAssets.SUFFIX) ->
                location.withPath(location.path.removeSuffix(AnimationAssets.SUFFIX) + LEGACY_SUFFIX)

            else -> location.withSuffix(LEGACY_SUFFIX)
        }
    }

    private fun upgradeLegacyMontageObject(json: Json, obj: JsonObject): JsonObject {
        val entries = obj.toMutableMap()
        if ("previewTarget" !in entries) {
            entries.remove("previewModel")?.let { entries["previewTarget"] = it }
        }
        if ("nodes" !in entries) {
            val bones = entries.remove("bones") as? JsonArray
            if (bones != null) {
                entries["nodes"] = JsonArray(bones.map { item ->
                    if (item is JsonObject && "bone" in item && "node" !in item) {
                        val copy = item.toMutableMap()
                        copy["node"] = copy.remove("bone")!!
                        JsonObject(copy)
                    } else item
                })
            }
        }
        if ("properties" !in entries) {
            entries.remove("tracks")?.let { entries["properties"] = it }
        }
        for (arrayKey in listOf("nodes", "properties", "clips")) {
            val array = entries[arrayKey] as? JsonArray ?: continue
            var changed = false
            val migrated = array.map { item ->
                val itemObj = item as? JsonObject ?: return@map item
                val rawPath = itemObj["path"] as? JsonArray ?: return@map item
                if ("target" in itemObj || rawPath.isEmpty()) return@map item
                val segments = runCatching { json.decodeFromJsonElement(pathSerializer, rawPath) }.getOrNull()
                    ?.takeIf { it.isNotEmpty() } ?: return@map item
                changed = true
                val copy = itemObj.toMutableMap()
                copy.remove("path")
                copy["target"] = json.encodeToJsonElement(SceneAddress.serializer(), SceneAddress.self(segments))
                JsonObject(copy)
            }
            if (changed) entries[arrayKey] = JsonArray(migrated)
        }
        return JsonObject(entries)
    }

    private val pathSerializer = ListSerializer(ScenePathSegment.serializer())
    private val windowsSerializer = ListSerializer(AnimationWindow.serializer())

    private fun decodeLegacySceneOp(json: Json, element: JsonElement): AnimationSceneOp {
        val obj = element as? JsonObject ?: throw SerializationException("Expected JSON object for AnimationSceneOp")
        val opElement = obj["op"] as? JsonObject ?: throw SerializationException("Missing 'op' in AnimationSceneOp")
        val windows = obj["windows"]?.let { json.decodeFromJsonElement(windowsSerializer, it) }
            ?: listOf(AnimationWindow())
        return AnimationSceneOp(op = decodeLegacyPrefabOp(json, opElement), windows = windows)
    }

    private fun decodeLegacyPrefabOp(json: Json, rawObj: JsonObject): PrefabOp {
        val obj = rawObj.upgradeLegacyMountJson() ?: rawObj
        val type = decodeStringOrNull(obj, "type") ?: throw SerializationException("Missing PrefabOp type")
        return when (type) {
            "add_node" -> PrefabOp.AddNode(
                parent = decodePath(json, obj, "parent", required = false),
                name = decodeString(obj, "name"),
                pose = decodeTag(obj, "pose", required = false),
                enabled = decodeBooleanOrNull(obj, "enabled") ?: true,
                id = decodeUuid(obj, "id", defaultRandom = true),
                source = decodeStringOrNull(obj, "source"),
            )

            "set_pose" -> PrefabOp.SetPose(
                path = decodePath(json, obj, "path", required = true),
                pose = checkNotNull(decodeTag(obj, "pose", required = true)),
            )

            "set_enabled" -> PrefabOp.SetEnabled(
                path = decodePath(json, obj, "path", required = true),
                enabled = decodeBoolean(obj, "enabled"),
            )

            "set_component" -> PrefabOp.SetComponent(
                path = decodePath(json, obj, "path", required = false),
                id = decodeUuid(obj, "id", defaultRandom = false),
                component = checkNotNull(decodeTag(obj, "component", required = true)),
            )

            "remove_component" -> PrefabOp.RemoveComponent(
                path = decodePath(json, obj, "path", required = false),
                id = decodeUuid(obj, "id", defaultRandom = false),
            )

            "set_source" -> PrefabOp.SetSource(
                path = decodePath(json, obj, "path", required = true),
                source = decodeStringOrNull(obj, "source"),
            )

            else -> throw SerializationException("Unknown PrefabOp type: $type")
        }
    }

    private fun decodePath(json: Json, obj: JsonObject, key: String, required: Boolean): List<ScenePathSegment> {
        val element = obj[key]
        if (element == null || element is JsonNull) {
            if (required) throw SerializationException("Missing PrefabOp '$key'")
            return emptyList()
        }
        return json.decodeFromJsonElement(pathSerializer, element)
    }

    private fun decodeString(obj: JsonObject, key: String): String =
        decodeStringOrNull(obj, key) ?: throw SerializationException("Missing PrefabOp '$key'")

    private fun decodeStringOrNull(obj: JsonObject, key: String): String? {
        val element = obj[key]
        if (element == null || element is JsonNull) return null
        return (element as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw SerializationException("Invalid string value for PrefabOp '$key'")
    }

    private fun decodeBoolean(obj: JsonObject, key: String): Boolean =
        decodeBooleanOrNull(obj, key) ?: throw SerializationException("Missing PrefabOp '$key'")

    private fun decodeBooleanOrNull(obj: JsonObject, key: String): Boolean? {
        val element = obj[key]
        if (element == null || element is JsonNull) return null
        return (element as? JsonPrimitive)?.booleanOrNull
            ?: throw SerializationException("Invalid boolean value for PrefabOp '$key'")
    }

    private fun decodeUuid(obj: JsonObject, key: String, defaultRandom: Boolean): UUID {
        val raw = decodeStringOrNull(obj, key)
        if (raw == null) {
            if (defaultRandom) return UUID.randomUUID()
            throw SerializationException("Missing PrefabOp '$key'")
        }
        return runCatching { UUID.fromString(raw) }.getOrElse {
            throw SerializationException("Invalid UUID for PrefabOp '$key': $raw", it)
        }
    }

    private fun decodeTag(obj: JsonObject, key: String, required: Boolean): CompoundTag? {
        val element = obj[key]
        if (element == null || element is JsonNull) {
            if (required) throw SerializationException("Missing PrefabOp '$key'")
            return null
        }
        val snbt = (element as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw SerializationException("Invalid SNBT value for PrefabOp '$key'")
        return runCatching { TagParser.parseTag(snbt) }.getOrElse {
            throw SerializationException("Invalid SNBT for PrefabOp '$key'", it)
        }
    }
}
