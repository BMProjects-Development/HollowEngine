package ru.hollowhorizon.hollowengine.common.animation

import kotlinx.serialization.*
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.*
import kotlinx.serialization.modules.SerializersModule
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.TagParser
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.colliders.ColliderShapeTypes
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.models.AnimatorLayerTypes
import ru.hollowhorizon.hollowengine.common.models.SharedAssets
import ru.hollowhorizon.hollowengine.common.playback.PlaybackSection
import ru.hollowhorizon.hollowengine.common.playback.PlaybackSections
import ru.hollowhorizon.hollowengine.common.playback.PlaybackStep
import ru.hollowhorizon.hollowengine.common.playback.TimelineEvent
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.migration.upgradeLegacyMount
import ru.hollowhorizon.hollowengine.common.scene.migration.upgradeLegacyMountJson
import ru.hollowhorizon.hollowengine.common.sounds.SoundFilterTypes
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import ru.hollowhorizon.hollowengine.common.utils.nbt.ICanDecodeTag
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.utils.nbt.TagModuleRevision
import ru.hollowhorizon.hollowengine.common.vfx.VfxModuleTypes
import java.util.*

/** One authored `.anim` clip playing this frame: where in it, how much it counts, and which subtree it targets. */
class AnimationMoment(
    val animation: AnimationAsset,
    val time: Float,
    val weight: Float,
    val scopePath: List<ScenePathSegment> = emptyList(),
)

/**
 * One authored `.anim` file laid out on a timeline: nested NLA [clips], node/bone transform and morph tracks,
 * scene operations active for time windows, component field tracks, and named events/sections.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class AnimationAsset(
    val previewTarget: String = "",
    val duration: Float = 1f,
    val clips: List<AnimationClipPlacement> = emptyList(),
    val nodes: List<NodeAnimationTrack> = emptyList(),
    val properties: List<PropertyAnimationTrack> = emptyList(),
    val sceneOps: List<AnimationSceneOp> = emptyList(),
    val events: List<TimelineEvent> = emptyList(),
    val sections: List<PlaybackSection> = emptyList(),
    @EncodeDefault private val formatVersion: Int = 1,
) {
    /** Every condition of its sections, to compile before playback asks them. */
    fun conditions(): List<String> = sections.flatMap(PlaybackSection::conditions).distinct()

    /** Plays from [from] for [by] seconds through the sections; see [PlaybackSections.advance]. */
    fun advance(
        from: Float,
        by: Float,
        entering: Boolean,
        condition: (String) -> Boolean,
        onSpan: (from: Float, to: Float, landed: Boolean) -> Unit = { _, _, _ -> },
    ): PlaybackStep = PlaybackSections.advance(sections, events, from, by, entering, condition, onSpan)

    /** Whether any section has rules, so where it is cannot be told from the time alone. */
    val hasRules: Boolean get() = sections.any(PlaybackSection::hasRules)

    companion object {
        val EMPTY = AnimationAsset()
    }
}

/** A stretch of an animation, from [start] to [end], or to the end of the animation when [end] is null. */
@Serializable
data class AnimationWindow(val start: Float = 0f, val end: Float? = null) {
    fun contains(time: Float): Boolean = time >= start && (end == null || time <= end)
}

/** A prefab/scene operation active during [windows] of an animation (non-persisted runtime effect). */
@Serializable
data class AnimationSceneOp(
    @Serializable(with = PrefabOpJsonSerializer::class) val op: PrefabOp,
    val windows: List<AnimationWindow> = listOf(AnimationWindow()),
) {
    fun isActive(time: Float): Boolean = windows.any { it.contains(time) }
}

/** What of a scene node / bone a [NodeAnimationTrack] drives. */
@Serializable
enum class NodeTrackProperty(val rest: Float) {
    /** Shifted in the parent's space, in blocks. */
    POSITION(0f),

    /** Turned in the node's own space, by Euler degrees about X, then Y, then Z. */
    ROTATION(0f),

    SCALE(1f),

    /** Whether the node, and what hangs under it, is enabled: enabled from 0.5 up. */
    ENABLED(1f),

    /** Morph target weights (one curve channel per morph target index). */
    WEIGHTS(0f),
}

/**
 * One transform, morph, or visibility track on a [ru.hollowhorizon.hollowengine.common.scene.SceneObject]
 * (including imported model bones), addressed by [target], relative [path], or [node] name.
 */
@Serializable
data class NodeAnimationTrack(
    val node: String = "",
    val property: NodeTrackProperty,
    val curves: List<TrackCurve> = emptyList(),
    val absoluteOrigin: Boolean = false,
    val target: SceneAddress? = null,
    val path: List<ScenePathSegment> = emptyList(),
) {
    /** The value of a 3-axis track at [time], one number per axis. */
    fun valueAt(time: Float): Vec3f {
        fun axis(channel: Int) =
            curves.firstOrNull { it.channel == channel && it.visible }?.keys?.takeIf { it.isNotEmpty() }
                ?.let { AnimCurve(it).valueAt(time) } ?: property.rest
        return Vec3f(axis(0), axis(1), axis(2))
    }

    /** Sampled morph target weights at [time]. */
    fun weightsAt(time: Float): FloatArray {
        val maxChannel = curves.maxOfOrNull { it.channel } ?: return FloatArray(0)
        if (maxChannel < 0) return FloatArray(0)
        return FloatArray(maxChannel + 1) { channel ->
            curves.firstOrNull { it.channel == channel && it.visible }?.keys?.takeIf { it.isNotEmpty() }
                ?.let { AnimCurve(it).valueAt(time) } ?: 0f
        }
    }

    /** Sampled enabled flag at [time] (`true` from 0.5 up). */
    fun enabledAt(time: Float): Boolean {
        val value = curves.firstOrNull { it.channel == 0 && it.visible }?.keys?.takeIf { it.isNotEmpty() }
            ?.let { AnimCurve(it).valueAt(time, property.rest, stepped = true) } ?: property.rest
        return value >= 0.5f
    }
}

/**
 * One field of one component an animation drives: found by [target] or relative [path] and [componentId].
 * [property] names the field as the component is stored; one curve per number in it.
 */
@Serializable
data class PropertyAnimationTrack(
    val target: SceneAddress? = null,
    val path: List<ScenePathSegment> = emptyList(),
    val componentId: @Serializable(ForUuid::class) UUID? = null,
    val property: String,
    val curves: List<TrackCurve> = emptyList(),
)

/**
 * Adapts [PrefabOp]'s Minecraft [CompoundTag] fields to/from SNBT strings when encoding `.anim` files as JSON,
 * while delegating NBT and binary formats directly to [PrefabOp.serializer].
 */
private object PrefabOpJsonSerializer : KSerializer<PrefabOp> {
    private val delegate = PrefabOp.serializer()
    private val pathSerializer = ListSerializer(ScenePathSegment.serializer())

    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun serialize(encoder: Encoder, value: PrefabOp) {
        if (encoder !is JsonEncoder) {
            delegate.serialize(encoder, value)
            return
        }
        val json = encoder.json
        val encodeDefaults = json.configuration.encodeDefaults
        val obj = buildJsonObject {
            when (value) {
                is PrefabOp.AddNode -> {
                    put("type", "add_node")
                    if (encodeDefaults || value.parent.isNotEmpty()) {
                        put("parent", json.encodeToJsonElement(pathSerializer, value.parent))
                    }
                    put("name", value.name)
                    if (encodeDefaults || value.pose != null) {
                        if (value.pose != null) put("pose", value.pose.toString())
                        else put("pose", JsonNull)
                    }
                    if (encodeDefaults || !value.enabled) put("enabled", value.enabled)
                    put("id", value.id.toString())
                    if (encodeDefaults || value.source != null) {
                        if (value.source != null) put("source", value.source) else put("source", JsonNull)
                    }
                }

                is PrefabOp.SetPose -> {
                    put("type", "set_pose")
                    put("path", json.encodeToJsonElement(pathSerializer, value.path))
                    put("pose", value.pose.toString())
                }

                is PrefabOp.SetEnabled -> {
                    put("type", "set_enabled")
                    put("path", json.encodeToJsonElement(pathSerializer, value.path))
                    put("enabled", value.enabled)
                }

                is PrefabOp.SetComponent -> {
                    put("type", "set_component")
                    if (encodeDefaults || value.path.isNotEmpty()) {
                        put("path", json.encodeToJsonElement(pathSerializer, value.path))
                    }
                    put("id", value.id.toString())
                    put("component", value.component.toString())
                }

                is PrefabOp.RemoveComponent -> {
                    put("type", "remove_component")
                    if (encodeDefaults || value.path.isNotEmpty()) {
                        put("path", json.encodeToJsonElement(pathSerializer, value.path))
                    }
                    put("id", value.id.toString())
                }

                is PrefabOp.SetSource -> {
                    put("type", "set_source")
                    put("path", json.encodeToJsonElement(pathSerializer, value.path))
                    if (encodeDefaults || value.source != null) {
                        if (value.source != null) put("source", value.source) else put("source", JsonNull)
                    }
                }
            }
        }
        encoder.encodeJsonElement(obj)
    }

    override fun deserialize(decoder: Decoder): PrefabOp {
        if (decoder is ICanDecodeTag) {
            val tag = decoder.decodeCompoundNBT()
            return NBTFormat.deserialize(delegate, tag.upgradeLegacyMount() ?: tag)
        }
        if (decoder !is JsonDecoder) return delegate.deserialize(decoder)
        val json = decoder.json
        val rawObj = decoder.decodeJsonElement() as? JsonObject
            ?: throw SerializationException("Expected JSON object for PrefabOp")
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

/** Reads and writes `.anim` files, with transparent upgrade from legacy `.montage` JSON keys. */
object AnimationFormat {
    private class Built(val revision: Int, val file: Json, val fields: Json)

    @Volatile
    private var cached: Built? = null

    private val built: Built
        get() {
            val revision = TagModuleRevision.current
            cached?.takeIf { it.revision == revision }?.let { return it }
            val module = SerializersModule {
                ColliderShapeTypes.registerInto(this)
                AnimatorLayerTypes.registerInto(this)
                ComponentDescriptorRegistry.registerVfxNodesInto(this)
                VfxModuleTypes.registerInto(this)
                SoundFilterTypes.registerInto(this)
            }
            val file = Json {
                serializersModule = module
                prettyPrint = true
                prettyPrintIndent = "  "
                ignoreUnknownKeys = true
                encodeDefaults = false
                allowComments = true
                allowTrailingComma = true
                classDiscriminator = "type"
            }
            val fields = Json {
                serializersModule = module
                ignoreUnknownKeys = true
                encodeDefaults = true
                classDiscriminator = "type"
            }
            return Built(revision, file, fields).also { cached = it }
        }

    private val json: Json get() = built.file

    /** Every field of a component, defaults too, for animating them by name; see [ru.hollowhorizon.hollowengine.common.models.ComponentFields]. */
    internal val fields: Json get() = built.fields

    fun read(text: String): AnimationAsset {
        if (text.isBlank()) return AnimationAsset.EMPTY
        val element = json.parseToJsonElement(text)
        val upgraded = if (element is JsonObject) upgradeLegacyMontageObject(element) else element
        return json.decodeFromJsonElement(AnimationAsset.serializer(), upgraded)
    }

    fun write(animation: AnimationAsset): String = json.encodeToString(AnimationAsset.serializer(), animation)

    private fun upgradeLegacyMontageObject(obj: JsonObject): JsonObject {
        val hasLegacy = "previewModel" in obj || "bones" in obj || "tracks" in obj
        if (!hasLegacy) return obj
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
        return JsonObject(entries)
    }
}

/** Authored `.anim` assets by id, with fallback lookup for legacy `.montage` files. */
object AnimationAssets {
    private val animAssets = SharedAssets("anim") { AnimationFormat.read(it.readBytes().decodeToString()) }
    private val legacyMontageAssets = SharedAssets("montage") { AnimationFormat.read(it.readBytes().decodeToString()) }

    fun of(id: String, client: Boolean): AnimationAsset? {
        if (id.isBlank()) return null
        val loc = locationOf(id)
        if (loc != null) {
            animAssets.of(loc, client)?.let { return it }
            readPrefabCompanion(loc)?.let { loaded ->
                animAssets.put(loc, loaded)
                return loaded
            }
        }
        return legacyLocationOf(id)?.let { legacyMontageAssets.of(it, client) }
    }

    private fun readPrefabCompanion(location: ResourceLocation): AnimationAsset? {
        val bytes = ScenePrefabs.readCompanion(location) ?: return null
        return runCatching { AnimationFormat.read(bytes.decodeToString()) }.getOrNull()
    }

    /** Puts an edited animation in place on both sides, as the editor does after saving it. */
    fun put(id: String, animation: AnimationAsset) {
        locationOf(id)?.let { animAssets.put(it, animation) }
    }

    fun locationOf(id: String): ResourceLocation? {
        if (id.isBlank()) return null
        val normalized = if ('#' in id) {
            CompanionMeta.expandHashReference(id, SUFFIX, LEGACY_SUFFIX) ?: return null
        } else id
        val location = ResourceLocation.tryParse(normalized) ?: return null
        return when {
            location.path.endsWith(SUFFIX) -> location
            location.path.endsWith(LEGACY_SUFFIX) -> location.withPath(location.path.removeSuffix(LEGACY_SUFFIX) + SUFFIX)
            else -> location.withSuffix(SUFFIX)
        }
    }

    private fun legacyLocationOf(id: String): ResourceLocation? {
        val normalized = if ('#' in id) {
            CompanionMeta.expandHashReference(id, SUFFIX, LEGACY_SUFFIX) ?: return null
        } else id
        val location = ResourceLocation.tryParse(normalized) ?: return null
        return when {
            location.path.endsWith(LEGACY_SUFFIX) -> location
            location.path.endsWith(SUFFIX) -> location.withPath(location.path.removeSuffix(SUFFIX) + LEGACY_SUFFIX)
            else -> location.withSuffix(LEGACY_SUFFIX)
        }
    }

    const val SUFFIX = ".anim"
    const val LEGACY_SUFFIX = ".montage"
}
