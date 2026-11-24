@file:UseSerializers(RigComponentSerializer::class)

package ru.hollowhorizon.hollowengine.common.models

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
import ru.hollowhorizon.hollowengine.common.colliders.ColliderShapeTypes
import ru.hollowhorizon.hollowengine.common.playback.PlaybackSection
import ru.hollowhorizon.hollowengine.common.playback.PlaybackSections
import ru.hollowhorizon.hollowengine.common.playback.PlaybackStep
import ru.hollowhorizon.hollowengine.common.playback.TimelineEvent
import ru.hollowhorizon.hollowengine.common.scene.PrefabOp
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.ScenePathSegment
import ru.hollowhorizon.hollowengine.common.scene.migration.LegacyNodePlacement
import ru.hollowhorizon.hollowengine.common.scene.migration.hadLegacyPlacement
import ru.hollowhorizon.hollowengine.common.scene.migration.legacyPlacementNode
import ru.hollowhorizon.hollowengine.common.sounds.SoundFilterTypes
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import ru.hollowhorizon.hollowengine.common.utils.nbt.TagModuleRevision
import ru.hollowhorizon.hollowengine.common.vfx.*
import java.util.*

/**
 * One authored action laid out on a timeline: clips of the model it plays on, things it hangs on the
 * model's rig for a while, fields of what hangs there it animates, and named events.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class Montage(
    val previewModel: String = "",
    val duration: Float = 1f,
    val clips: List<MontageClip> = emptyList(),
    val attachments: List<MontageAttachment> = emptyList(),
    val tracks: List<MontageTrack> = emptyList(),
    val bones: List<MontageBoneTrack> = emptyList(),
    val events: List<MontageEvent> = emptyList(),
    val sections: List<PlaybackSection> = emptyList(),
    val createdNodes: Map<String, RigBoneOrigin> = emptyMap(),
    val sceneOps: List<MontageSceneOp> = emptyList(),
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
        val EMPTY = Montage()
    }
}

/**
 * A stretch of one clip of the model: from [start] on the montage's timeline, for [length] seconds, from
 * [from] seconds into the clip. Clips that overlap share the bones they both move, by their fades.
 */
@Serializable
data class MontageClip(
    val id: String,
    val animation: String,
    val start: Float = 0f,
    val length: Float = 1f,
    val from: Float = 0f,
    val speed: Float = 1f,
    val loop: Boolean = false,
    val fadeIn: Float = 0f,
    val fadeOut: Float = 0f,
    val mask: BoneMask = BoneMask.full(),
    val row: Int = 0,
    val weight: List<VfxKey> = emptyList(),
) {
    val end: Float get() = start + length
}

@Serializable
data class MontageAttachment(
    val bone: String? = null,
    val spec: Any,
    val windows: List<MontageWindow> = listOf(MontageWindow()),
    val target: SceneAddress? = null,
) {
    fun isActive(time: Float): Boolean = windows.any { it.contains(time) }
}

/** A prefab/scene operation active during [windows] of a montage (non-persisted runtime effect). */
@Serializable
data class MontageSceneOp(
    @Serializable(with = PrefabOpMontageSerializer::class) val op: PrefabOp,
    val windows: List<MontageWindow> = listOf(MontageWindow()),
) {
    fun isActive(time: Float): Boolean = windows.any { it.contains(time) }
}

private object PrefabOpMontageSerializer : KSerializer<PrefabOp> {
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
                }

                is PrefabOp.MountPrefab -> {
                    put("type", "mount_prefab")
                    if (encodeDefaults || value.parent.isNotEmpty()) {
                        put("parent", json.encodeToJsonElement(pathSerializer, value.parent))
                    }
                    put("name", value.name)
                    put("prefab", value.prefab)
                    if (encodeDefaults || value.pose != null) {
                        if (value.pose != null) put("pose", value.pose.toString())
                        else put("pose", JsonNull)
                    }
                    if (encodeDefaults || !value.enabled) put("enabled", value.enabled)
                    put("id", value.id.toString())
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
            }
        }
        encoder.encodeJsonElement(obj)
    }

    override fun deserialize(decoder: Decoder): PrefabOp {
        if (decoder !is JsonDecoder) return delegate.deserialize(decoder)
        val json = decoder.json
        val obj = decoder.decodeJsonElement() as? JsonObject
            ?: throw SerializationException("Expected JSON object for PrefabOp")
        val type = decodeStringOrNull(obj, "type") ?: throw SerializationException("Missing PrefabOp type")
        return when (type) {
            "add_node" -> PrefabOp.AddNode(
                parent = decodePath(json, obj, "parent", required = false),
                name = decodeString(obj, "name"),
                pose = decodeTag(obj, "pose", required = false),
                enabled = decodeBooleanOrNull(obj, "enabled") ?: true,
                id = decodeUuid(obj, "id", defaultRandom = true),
            )

            "mount_prefab" -> PrefabOp.MountPrefab(
                parent = decodePath(json, obj, "parent", required = false),
                name = decodeString(obj, "name"),
                prefab = decodeString(obj, "prefab"),
                pose = decodeTag(obj, "pose", required = false),
                enabled = decodeBooleanOrNull(obj, "enabled") ?: true,
                id = decodeUuid(obj, "id", defaultRandom = true),
            )

            "set_pose" -> PrefabOp.SetPose(
                path = decodePath(json, obj, "path", required = true),
                pose = checkNotNull(decodeTag(obj, "pose", required = true)),
            )

            "set_enabled" -> PrefabOp.SetEnabled(
                path = decodePath(json, obj, "path", required = true),
                enabled = decodeBooleanOrNull(obj, "enabled")
                    ?: throw SerializationException("Missing PrefabOp 'enabled'"),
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

            else -> throw SerializationException("Unknown PrefabOp type '$type'")
        }
    }

    private fun decodePath(json: Json, obj: JsonObject, key: String, required: Boolean): List<ScenePathSegment> {
        val element = obj[key]
        if (element == null) {
            if (required) throw SerializationException("Missing PrefabOp '$key'")
            return emptyList()
        }
        return json.decodeFromJsonElement(pathSerializer, element)
    }

    private fun decodeStringOrNull(obj: JsonObject, key: String): String? =
        (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun decodeString(obj: JsonObject, key: String): String =
        decodeStringOrNull(obj, key) ?: throw SerializationException("Missing PrefabOp '$key'")

    private fun decodeBooleanOrNull(obj: JsonObject, key: String): Boolean? =
        (obj[key] as? JsonPrimitive)?.booleanOrNull

    private fun decodeUuid(obj: JsonObject, key: String, defaultRandom: Boolean): UUID {
        val raw = decodeStringOrNull(obj, key)
            ?: return if (defaultRandom) UUID.randomUUID() else throw SerializationException("Missing PrefabOp '$key'")
        return runCatching { UUID.fromString(raw) }.getOrElse {
                throw SerializationException(
                    "Invalid UUID for PrefabOp '$key': $raw",
                    it
                )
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
                throw SerializationException(
                    "Invalid SNBT for PrefabOp '$key'",
                    it
                )
            }
    }
}

/** A stretch of the montage, from [start] to [end], or to the end of the montage when [end] is null. */
@Serializable
data class MontageWindow(val start: Float = 0f, val end: Float? = null) {
    fun contains(time: Float): Boolean = time >= start && (end == null || time <= end)
}

/** What of a bone a [MontageBoneTrack] moves. */
@Serializable
enum class MontageBoneProperty(val rest: Float) {
    /** Shifted in the parent's space, in blocks of the model. */
    POSITION(0f),

    /** Turned in the bone's own space, by Euler degrees about X, then Y, then Z. */
    ROTATION(0f),

    SCALE(1f),

    /** Whether the bone, and what hangs under it, is drawn: shown from one half up, a flag keyed as a number. */
    VISIBLE(1f),
}

/**
 * One part of a bone the montage moves by keys, over whatever its clips do to it, the way a rig pose does:
 * the clips play, and the bone is shifted, turned or scaled from there. One curve per axis.
 */
@Serializable
data class MontageBoneTrack(
    val bone: String,
    val property: MontageBoneProperty,
    val curves: List<VfxTrackCurve> = emptyList(),
    val absoluteOrigin: Boolean = false,
    val target: SceneAddress? = null,
) {
    /** The value of the track at [time], one number per axis. */
    fun valueAt(time: Float): Vec3f {
        fun axis(channel: Int) =
            curves.firstOrNull { it.channel == channel && it.visible }?.keys?.takeIf { it.isNotEmpty() }
                ?.let { VfxCurve(it).valueAt(time) } ?: property.rest
        return Vec3f(axis(0), axis(1), axis(2))
    }
}

/**
 * One field of one attachment the montage animates: of its own or of the model's rig, found by [bone] and
 * [attachment] id (or [target] and [componentId] on native scenes). [property] names the field as the attachment
 * is stored; one curve per number in it. While the montage plays, the field takes the track's value over what is authored.
 */
@Serializable
data class MontageTrack(
    val bone: String? = null,
    val attachment: String,
    val property: String,
    val curves: List<VfxTrackCurve> = emptyList(),
    val target: SceneAddress? = null,
    val componentId: @Serializable(ForUuid::class) UUID? = null,
) {
    internal val migratedNode by lazy(LazyThreadSafetyMode.PUBLICATION) { legacyPlacementNode(bone, attachment) }
}

/** A named moment of the montage, for scripts to act on and for its sections to jump to. */
typealias MontageEvent = TimelineEvent

/** Plays a montage for as long as the controller stays in the state, looped by default like a clip. */
@Serializable
@SerialName("hollowengine:animator/state/montage")
data class MontageStateSpec(
    override val id: String,
    val montage: String = "",
    val playMode: AnimationPlayMode = AnimationPlayMode.Loop,
    val speed: AnimationExpression = AnimationExpression.ONE,
) : AnimationControllerStateSpec() {
    override fun withId(id: String) = copy(id = id)

    override fun expressions() = listOf(speed)
}

/**
 * A montage played on an entity over the rest of its animator, from [startGameTime] on the level clock,
 * so both sides play it in step without a packet per frame. It fades out once it has played through, or
 * from [stopAtGameTime] when it is stopped early.
 */
@Serializable
@SerialName("hollowengine:animator/montage")
data class MontageLayerSpec(
    override val id: String = newAnimationLayerId("montage"),
    val montage: String,
    val speed: Float = 1f,
    override val weight: AnimationExpression = AnimationExpression.ONE,
    override val priority: Int = PRIORITY,
    override val blendMode: LayerBlendMode = LayerBlendMode.Override,
    override val mask: BoneMask = BoneMask.full(),
    override val fadeIn: Float = 0.2f,
    override val fadeOut: Float = 0.2f,
    val startGameTime: Long? = null,
    val stopAtGameTime: Long? = null,
    val removeAtGameTime: Long? = null,
    val anchorGameTime: Long? = null,
    val anchorTime: Float = 0f,
    val anchorEntering: Boolean = true,
) : AnimatorLayerSpec() {
    override fun withCommon(
        id: String,
        weight: AnimationExpression,
        priority: Int,
        blendMode: LayerBlendMode,
        mask: BoneMask,
        fadeIn: Float,
        fadeOut: Float,
    ) = copy(
        id = id, weight = weight, priority = priority, blendMode = blendMode,
        mask = mask, fadeIn = fadeIn, fadeOut = fadeOut,
    )

    /**
     * Where this playback is at [gameTime] on the level clock, counted fully, for what asks which things it
     * hangs on the model rather than how it looks; null when it has no start or its montage cannot be read.
     */
    fun momentAt(gameTime: Long, client: Boolean, condition: (String) -> Boolean): MontageMoment? {
        val montage = MontageAssets.of(this.montage, client) ?: return null
        val step = played(montage, gameTime, 0f, condition) ?: return null
        return MontageMoment(montage, step.time.coerceIn(0f, montage.duration), 1f)
    }

    /**
     * How far [montage] has played at [gameTicks] and [partialTick] on the level clock, past its end once it has
     * played through, with [condition] answering the rules of its sections; null without a start.
     */
    fun played(
        montage: Montage,
        gameTicks: Long,
        partialTick: Float,
        condition: (String) -> Boolean,
        onSpan: (from: Float, to: Float, landed: Boolean) -> Unit = { _, _, _ -> },
    ): PlaybackStep? {
        val anchor = anchorGameTime ?: startGameTime ?: return null
        val elapsed = ((gameTicks - anchor) + partialTick) / TICKS_PER_SECOND * speed
        return montage.advance(anchorTime, elapsed.coerceAtLeast(0f), anchorEntering, condition, onSpan)
    }

    companion object {
        /** Above the model's own layers, so an action covers whatever the controller is doing. */
        const val PRIORITY = 100

        private const val TICKS_PER_SECOND = 20f
    }
}

/** Reads and writes json `.montage` files. */
object MontageFormat {
    private class Built(val revision: Int, val file: Json, val fields: Json)

    @Volatile
    private var cached: Built? = null

    /** Built again whenever the kinds of rig attachment change, as when an addon loads. */
    private val built: Built
        get() {
            val revision = TagModuleRevision.current
            cached?.takeIf { it.revision == revision }?.let { return it }
            val module = SerializersModule {
                ColliderShapeTypes.registerInto(this)
                VfxNodeTypes.registerInto(this)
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

    /** Every field of an attachment, defaults too, for animating them by name; see [RigFields]. */
    internal val fields: Json get() = built.fields

    fun read(text: String): Montage {
        if (text.isBlank()) return Montage.EMPTY
        val format = json
        val data = format.parseToJsonElement(text)
        val montage = format.decodeFromJsonElement(Montage.serializer(), data)
        if (data !is JsonObject || "formatVersion" in data) return montage
        val stored = data["attachments"] as? JsonArray ?: return montage
        val nodes = LinkedHashMap(montage.createdNodes)
        val renamed = HashMap<Pair<String?, String>, String>()
        val attachments = montage.attachments.mapIndexed { index, attachment ->
            if (!attachment.spec.hadLegacyPlacement()) return@mapIndexed attachment
            val key = attachment.bone to attachment.spec.rigId
            val name = legacyPlacementNode(key.first, key.second)
            val spec = (stored.getOrNull(index) as? JsonObject)?.get("spec")
            val placement = spec?.let { format.decodeFromJsonElement(LegacyNodePlacement.serializer(), it) }
                ?: LegacyNodePlacement()
            nodes[name] = placement.origin(attachment.bone)
            renamed[key] = name
            attachment.copy(bone = name)
        }
        val bones = montage.bones.toMutableList()
        val tracks = montage.tracks.mapNotNull { track ->
            val bone = renamed[track.bone to track.attachment] ?: return@mapNotNull track
            val property = legacyPlacementProperty(track.property) ?: return@mapNotNull track.copy(bone = bone)
            val curves = if (property == MontageBoneProperty.SCALE) {
                track.curves.firstOrNull { it.channel == 0 }?.let { curve -> List(3) { curve.copy(channel = it) } }
                    .orEmpty()
            } else track.curves
            bones += MontageBoneTrack(bone, property, curves, absoluteOrigin = true)
            null
        }
        return montage.copy(attachments = attachments, tracks = tracks, bones = bones, createdNodes = nodes)
    }

    fun write(montage: Montage): String = json.encodeToString(Montage.serializer(), montage)
}

/** Montages by id, as `<namespace>:montages/<name>`, the `.montage` suffix optional. */
object MontageAssets {
    private val assets = SharedAssets("montage") { MontageFormat.read(it.readBytes().decodeToString()) }

    fun of(id: String, client: Boolean): Montage? = locationOf(id)?.let { assets.of(it, client) }

    /** Puts an edited montage in place on both sides, as the editor does after saving it. */
    fun put(id: String, montage: Montage) {
        locationOf(id)?.let { assets.put(it, montage) }
    }

    fun locationOf(id: String): ResourceLocation? {
        if (id.isBlank()) return null
        val location = ResourceLocation.tryParse(id) ?: return null
        return if (location.path.endsWith(SUFFIX)) location else location.withSuffix(SUFFIX)
    }

    private const val SUFFIX = ".montage"
}
