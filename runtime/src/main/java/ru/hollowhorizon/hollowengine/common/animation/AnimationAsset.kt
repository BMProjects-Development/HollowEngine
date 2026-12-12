package ru.hollowhorizon.hollowengine.common.animation

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.NbtIo
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.common.animation.migration.LegacyAnimationMigration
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
import ru.hollowhorizon.hollowengine.common.sounds.SoundFilterTypes
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.utils.nbt.TagModuleRevision
import ru.hollowhorizon.hollowengine.common.vfx.VfxModuleTypes
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.*

/** Shared scene-node addressing contract implemented by animation tracks and NLA clip placements. */
interface AnimationTarget {
    val target: SceneAddress?

    /** Resolves the addressed node under [root], or `null` when targeting the root itself (`null`) or unresolvable. */
    fun resolveTargetNode(root: SceneObject): SceneObject? = target?.let(root::resolveAddress)
}

/** Builds a local `SELF` [SceneAddress] for non-empty [path], or `null` for the root itself. */
fun sceneTargetOf(path: List<ScenePathSegment>): SceneAddress? =
    if (path.isEmpty()) null else SceneAddress.self(path)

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
    @EncodeDefault private val formatVersion: Int = 2,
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
    val op: PrefabOp,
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
 * One transform, morph, or visibility track on a [SceneObject] (including imported model bones),
 * addressed by [target] (or [node] name fallback for reusable animations).
 */
@Serializable
data class NodeAnimationTrack(
    val node: String = "",
    val property: NodeTrackProperty,
    val curves: List<TrackCurve> = emptyList(),
    val absoluteOrigin: Boolean = false,
    override val target: SceneAddress? = null,
) : AnimationTarget {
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
 * One field of one component an animation drives: found by [target] (`null` = root) and [componentId].
 * [property] names the field as the component is stored; one curve per number in it.
 */
@Serializable
data class PropertyAnimationTrack(
    override val target: SceneAddress? = null,
    val componentId: @Serializable(ForUuid::class) UUID? = null,
    val property: String,
    val curves: List<TrackCurve> = emptyList(),
) : AnimationTarget {
    @Transient
    @Volatile
    internal var resolvedProperty: Pair<String, SchemaPath>? = null
}

/**
 * Compact binary NBT serialization for `.anim` assets (matching `.prefab` binary NBT and `.animator`).
 * Legacy JSON `.anim`/`.montage` payloads are delegated to [LegacyAnimationMigration].
 */
object AnimationFormat {
    private class Built(val revision: Int, val legacyJson: Json, val fields: Json)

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
            val legacyJson = Json {
                serializersModule = module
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
            return Built(revision, legacyJson, fields).also { cached = it }
        }

    /** Used only by [LegacyAnimationMigration] for reading pre-NBT JSON files. */
    internal val legacyJson: Json get() = built.legacyJson

    /** Every field of a component, defaults too, for animating them by name; see [ru.hollowhorizon.hollowengine.common.models.ComponentFields]. */
    internal val fields: Json get() = built.fields

    fun read(bytes: ByteArray): AnimationAsset {
        if (bytes.isEmpty()) return AnimationAsset.EMPTY
        if (ScenePrefab.isBinaryNbt(bytes)) {
            val tag = DataInputStream(bytes.inputStream()).use(NbtIo::read)
            return NBTFormat.deserialize(AnimationAsset.serializer(), tag)
        }
        return LegacyAnimationMigration.readLegacyJson(bytes)
    }

    fun write(animation: AnimationAsset): ByteArray {
        val tag = NBTFormat.omittingDefaults.serialize(AnimationAsset.serializer(), animation) as CompoundTag
        return ByteArrayOutputStream().also { NbtIo.write(tag, DataOutputStream(it)) }.toByteArray()
    }
}

/** Authored `.anim` assets by id. */
object AnimationAssets {
    private val animAssets = SharedAssets("anim") { AnimationFormat.read(it.readBytes()) }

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
        return LegacyAnimationMigration.loadLegacyMontage(id, client)
    }

    private fun readPrefabCompanion(location: ResourceLocation): AnimationAsset? {
        val bytes = ScenePrefabs.readCompanion(location) ?: return null
        return runCatching { AnimationFormat.read(bytes) }.getOrNull()
    }

    /** Puts an edited animation in place on both sides, as the editor does after saving it. */
    fun put(id: String, animation: AnimationAsset) {
        locationOf(id)?.let { animAssets.put(it, animation) }
    }

    fun locationOf(id: String): ResourceLocation? {
        if (id.isBlank()) return null
        val normalized = if ('#' in id) {
            CompanionMeta.expandHashReference(id, SUFFIX, LegacyAnimationMigration.LEGACY_SUFFIX) ?: return null
        } else id
        val location = ResourceLocation.tryParse(normalized) ?: return null
        return when {
            location.path.endsWith(SUFFIX) -> location
            location.path.endsWith(LegacyAnimationMigration.LEGACY_SUFFIX) ->
                location.withPath(location.path.removeSuffix(LegacyAnimationMigration.LEGACY_SUFFIX) + SUFFIX)

            else -> location.withSuffix(SUFFIX)
        }
    }

    const val SUFFIX = ".anim"
    const val LEGACY_SUFFIX = LegacyAnimationMigration.LEGACY_SUFFIX
}
