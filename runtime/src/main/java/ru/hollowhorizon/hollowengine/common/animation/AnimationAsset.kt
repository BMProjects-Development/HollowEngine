package ru.hollowhorizon.hollowengine.common.animation

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.NbtIo
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import java.nio.file.Files
import java.nio.file.Path
import ru.hollowhorizon.hollowengine.common.models.SharedAssets
import ru.hollowhorizon.hollowengine.common.playback.PlaybackSection
import ru.hollowhorizon.hollowengine.common.playback.PlaybackSections
import ru.hollowhorizon.hollowengine.common.playback.PlaybackStep
import ru.hollowhorizon.hollowengine.common.playback.TimelineEvent
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForCompoundNBT
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.*

/** Shared scene-node addressing contract implemented by animation tracks and NLA clip placements. */
interface AnimationTarget {
    val target: SceneAddress?

    /** Resolves the addressed node under [root], or `null` when targeting the root itself (`null`) or unresolvable. */
    fun resolveTargetNode(root: SceneObject): SceneObject? = target?.let {
        if (!it.isScene && it.relative && !it.isExternal) root.resolveRelative(it.path) else root.resolveAddress(it)
    }
}

/** Builds a local relative [SceneAddress] for non-empty [path], or `null` for the root itself. */
fun sceneTargetOf(path: List<String>): SceneAddress? =
    if (path.isEmpty()) null else SceneAddress.self(path)

/** One authored `.anim` clip playing this frame: where in it, how much it counts, and which subtree it targets. */
class AnimationMoment(
    val animation: AnimationAsset,
    val time: Float,
    val weight: Float,
    val scopePath: List<String> = emptyList(),
) {
    internal var contributions: List<ClipContribution> = emptyList()
    internal var additive = false
}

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
    val attachments: List<AnimationAttachment> = emptyList(),
    val events: List<TimelineEvent> = emptyList(),
    val sections: List<PlaybackSection> = emptyList(),
    @EncodeDefault private val formatVersion: Int = 2,
    val companionOwner: String = "",
) {
    /** Companion references remain local when the owning asset and its folder move together. */
    internal fun relativeTo(id: String): AnimationAsset =
        if (companionOwner.isEmpty()) this else relativeToOwner(CompanionMeta.toHashReference(id).substringBefore('#', ""))

    /** Rebase only references inside the owning document's companion directory. */
    fun relativeToOwner(owner: String): AnimationAsset {
        if (companionOwner.isEmpty()) return this
        if (owner.isEmpty() || owner == companionOwner) return this
        fun moved(reference: String): String {
            val path = CompanionMeta.toHashReference(reference)
            return if (path == companionOwner || path.startsWith("$companionOwner#"))
                owner + path.removePrefix(companionOwner) else reference
        }
        return copy(
            companionOwner = owner, previewTarget = moved(previewTarget),
            clips = clips.map { it.copy(clip = moved(it.clip)) },
        )
    }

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

/** A component supplied by the clip on a node relative to its playback root. */
@Serializable
data class AnimationAttachment(
    override val target: SceneAddress,
    val id: @Serializable(ForUuid::class) UUID,
    val component: @Serializable(ForCompoundNBT::class) CompoundTag,
    val windows: List<AnimationWindow> = listOf(AnimationWindow()),
) : AnimationTarget {
    init {
        require(target.relative && !target.isExternal) { "Attachment targets must be relative to the clip root" }
    }

    fun isActive(time: Float): Boolean = windows.any { it.contains(time) }
}

/** What of a scene node / bone a [NodeAnimationTrack] drives. */
@Serializable
enum class NodeTrackProperty(val rest: Float) {
    /** Shifted in the parent's space, in blocks. */
    POSITION(0f),

    /** Turned in the node's own space. [NodeAnimationTrack.rotationChannels] defaults to XYZ degrees. */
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
    val rotationChannels: RotationChannels = RotationChannels.XYZ,
    val editing: TrackEditing = TrackEditing(),
) : AnimationTarget {
    init {
        require(target?.isScene != true || property == NodeTrackProperty.POSITION || property == NodeTrackProperty.ROTATION) {
            "Only position and rotation can drive a scene"
        }
        require(rotationChannels == RotationChannels.XYZ || property == NodeTrackProperty.ROTATION && !absoluteOrigin)
    }

    private fun axis(time: Float, channel: Int, fallback: Float = property.rest) =
        curves.firstOrNull { it.channel == channel && it.visible }?.keys?.takeIf { it.isNotEmpty() }
            ?.let { AnimCurve(it).valueAt(time) } ?: fallback

    private fun vector(time: Float) = Vec3f(axis(time, 0), axis(time, 1), axis(time, 2))
    private fun scalar(time: Float) =
        if (rotationChannels == RotationChannels.VIEW_QUATERNION) axis(time, 3, 1f) else 1f

    internal fun rotationAt(time: Float) = rotationChannels.orientation(vector(time), scalar(time))

    /** The editor exposes local XYZ degrees even when the source uses view angles. */
    fun valueAt(time: Float): Vec3f = if (rotationChannels == RotationChannels.XYZ) vector(time)
        else rotationChannels.toXyz(vector(time), scalar(time))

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
 * [property] names the field as the component is stored; use either numeric curves or typed steps.
 */
@Serializable(with = PropertyTrackSerializer::class)
data class PropertyAnimationTrack(
    override val target: SceneAddress? = null,
    val componentId: @Serializable(ForUuid::class) UUID? = null,
    val property: String,
    val curves: List<TrackCurve> = emptyList(),
    val discrete: List<DiscreteKey> = emptyList(),
    val discreteVisible: Boolean = true,
    val valueType: String = discrete.firstOrNull()?.value?.typeId.orEmpty(),
    val editing: TrackEditing = TrackEditing(),
) : AnimationTarget {
    init {
        require(discrete.all { it.value.typeId == valueType }) { "Mixed value types for $property" }
        require(curves.isEmpty() || discrete.isEmpty()) { "Mixed channel types for $property" }
    }

    fun discreteAt(time: Float): DiscreteValue? {
        if (!discreteVisible) return null
        var latest: DiscreteKey? = null
        for (key in discrete) if (key.time <= time && (latest == null || key.time >= latest.time)) latest = key
        return latest?.value
    }
}

object AnimationFormat {
    fun read(bytes: ByteArray): AnimationAsset {
        if (bytes.isEmpty()) return AnimationAsset.EMPTY
        val tag = DataInputStream(bytes.inputStream()).use(NbtIo::read)
        return NBTFormat.deserialize(AnimationAsset.serializer(), tag)
    }

    fun write(animation: AnimationAsset): ByteArray {
        val tag = NBTFormat.omittingDefaults.serialize(AnimationAsset.serializer(), animation) as CompoundTag
        return ByteArrayOutputStream().also { NbtIo.write(tag, DataOutputStream(it)) }.toByteArray()
    }
}

/** Authored `.anim` assets by id. */
object AnimationAssets {
    private val animAssets = SharedAssets<AnimationAsset>("anim", resolve = { location, asset ->
        asset?.relativeTo(location.toString()) ?: readCompanion(location, DirectoryManager.HOLLOW_ENGINE)
    }) { AnimationFormat.read(it.readBytes()) }

    fun of(id: String, client: Boolean): AnimationAsset? = locationOf(id)?.let { animAssets.of(it, client) }

    internal val revision get() = animAssets.revision
    internal fun loaded(client: Boolean) = animAssets.loaded(client)

    internal fun readCompanion(location: ResourceLocation, root: Path): AnimationAsset? {
        val path = location.path
        if (!path.endsWith(SUFFIX)) return null
        return runCatching {
            val bytes = when {
                path.startsWith(ScenePrefabs.PREFIX) || !CompanionMeta.isInsideCompanionFolder(path) ||
                    location.namespace != ScenePrefabs.sandboxNamespace ->
                    ScenePrefabs.readCompanion(location)
                else -> {
                    val file = root.resolve(path).normalize()
                    if (!file.startsWith(root) || !Files.isRegularFile(file) || !file.toRealPath().startsWith(root.toRealPath())) return null
                    Files.readAllBytes(file)
                }
            } ?: return null
            AnimationFormat.read(bytes).relativeTo(location.toString())
        }.getOrNull()
    }

    internal fun invalidate(id: String) {
        locationOf(id)?.let(animAssets::invalidate)
    }

    /** Puts an edited animation in place on both sides, as the editor does after saving it. */
    fun put(id: String, animation: AnimationAsset) {
        locationOf(id)?.let { animAssets.put(it, animation.relativeTo(it.toString())) }
    }

    fun locationOf(id: String): ResourceLocation? {
        if (id.isBlank()) return null
        val normalized = if ('#' in id) {
            CompanionMeta.expandHashReference(id, SUFFIX) ?: return null
        } else id
        val location = ResourceLocation.tryParse(normalized) ?: return null
        return if (location.path.endsWith(SUFFIX)) location else location.withSuffix(SUFFIX)
    }

    const val SUFFIX = ".anim"
}
