package ru.hollowhorizon.hollowengine.common.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.nbt.NbtIo
import ru.hollowhorizon.hollowengine.api.schema.SchemaCopyable
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.animation.ClipCursor
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import ru.hollowhorizon.hollowengine.common.playback.PlaybackStep
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.utils.nbt.save
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.util.*

private const val LAYER_LANG = "hollowengine.component.hollowengine.animator.layer"

/**
 * Everything a model animates with: a stack of layers, blended in priority order.
 */
@Serializable
data class Animator(
    val layers: List<AnimatorLayerSpec> = emptyList(),
    /**
     * Where the editor left each state on its canvas, keyed by [graphKey].
     */
    val layout: Map<String, GraphPoint> = emptyMap(),
)

@Serializable
data class GraphPoint(val x: Float = 0f, val y: Float = 0f)

/** Names one state of one layer in [Animator.layout]. */
fun graphKey(layerId: String, stateId: String): String = "$layerId/$stateId"

/**
 * One entry of an [Animator]'s stack.
 */
@Serializable
abstract class AnimatorLayerSpec : SchemaCopyable {
    abstract val id: String
    abstract val weight: AnimationExpression
    abstract val priority: Int
    abstract val blendMode: LayerBlendMode
    abstract val mask: BoneMask
    abstract val fadeIn: Float
    abstract val fadeOut: Float

    /**
     * A copy with the shared fields replaced, whichever kind of layer this is.
     */
    abstract fun withCommon(
        id: String = this.id,
        weight: AnimationExpression = this.weight,
        priority: Int = this.priority,
        blendMode: LayerBlendMode = this.blendMode,
        mask: BoneMask = this.mask,
        fadeIn: Float = this.fadeIn,
        fadeOut: Float = this.fadeOut,
    ): AnimatorLayerSpec

    /**
     * Every expression this layer evaluates, so the animator bakes them all in one pass.
     */
    open fun expressions(): List<AnimationExpression> = listOf(weight)
}

@Serializable
@SerialName("hollowengine:animator/clip")
@EditorName("$LAYER_LANG.clip")
@SchemaType
data class ClipAnimationLayerSpec(
    @EditorName("$LAYER_LANG.id")
    override val id: String = newAnimationLayerId("clip"),
    @EditorName("$LAYER_LANG.animation")
    @EditorAsset("anim")
    val animation: String,
    @EditorName("$LAYER_LANG.play_mode")
    val playMode: AnimationPlayMode = AnimationPlayMode.Once,
    @EditorName("$LAYER_LANG.speed")
    val speed: AnimationExpression = AnimationExpression.ONE,
    @EditorName("$LAYER_LANG.weight")
    override val weight: AnimationExpression = AnimationExpression.ONE,
    @EditorName("$LAYER_LANG.priority")
    override val priority: Int = 0,
    @EditorName("$LAYER_LANG.blend_mode")
    override val blendMode: LayerBlendMode = LayerBlendMode.Override,
    @EditorName("$LAYER_LANG.mask")
    override val mask: BoneMask = BoneMask.full(),
    @EditorName("$LAYER_LANG.fade_in")
    override val fadeIn: Float = 0f,
    @EditorName("$LAYER_LANG.fade_out")
    override val fadeOut: Float = 0f,
    @EditorName("$LAYER_LANG.reference_pose")
    @EditorAsset("anim")
    val referencePose: String? = null,
    @EditorName("$LAYER_LANG.remove_on_end")
    val removeOnEnd: Boolean = playMode == AnimationPlayMode.Once,
    @EditorHidden
    val removeAtGameTime: Long? = null,
    @EditorHidden
    val stopAtGameTime: Long? = null,
    @EditorHidden
    val startGameTime: Long? = null,
    @EditorHidden
    val anchorGameTime: Long? = null,
    @EditorHidden
    val anchorTime: Float = 0f,
    @EditorHidden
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

    override fun expressions() = listOf(weight, speed)

    /**
     * Where [animation] is at [gameTime] + [partialTick], played forward from its anchor or start tick.
     * Null when this layer is not bound to game time (e.g. preview playback).
     */
    fun played(
        animation: AnimationAsset,
        gameTime: Long,
        partialTick: Float,
        speed: Float,
        condition: (String) -> Boolean,
    ): PlaybackStep? {
        val origin = anchorGameTime ?: startGameTime ?: return null
        val elapsed = (((gameTime - origin).toFloat() + partialTick) / 20f).coerceAtLeast(0f)
        return advanceFromAnchor(animation, elapsed * speed.coerceAtLeast(0.01f), condition) { _, _, _ -> }
    }

    internal fun advanceFromAnchor(
        animation: AnimationAsset, elapsed: Float, condition: (String) -> Boolean,
        onSpan: (Float, Float, Boolean) -> Unit,
    ): PlaybackStep {
        val from = if (anchorGameTime != null) anchorTime else 0f
        val entering = if (anchorGameTime != null) anchorEntering else true
        return ClipCursor(from, entering).advance(animation, elapsed, playMode, condition, onSpan)
    }
}

@Serializable
@SerialName("hollowengine:animator/controller")
@EditorName("$LAYER_LANG.controller")
@SchemaType
data class AnimationControllerLayerSpec(
    @EditorName("$LAYER_LANG.id")
    override val id: String = newAnimationLayerId("controller"),
    @EditorName("$LAYER_LANG.states")
    val states: List<AnimationControllerStateSpec> = emptyList(),
    @EditorName("$LAYER_LANG.transitions")
    val transitions: List<AnimationControllerTransitionSpec> = emptyList(),
    @EditorName("$LAYER_LANG.entry_state")
    val entryState: String? = states.firstOrNull()?.id,
    @EditorName("$LAYER_LANG.weight")
    override val weight: AnimationExpression = AnimationExpression.ONE,
    @EditorName("$LAYER_LANG.priority")
    override val priority: Int = 0,
    @EditorName("$LAYER_LANG.blend_mode")
    override val blendMode: LayerBlendMode = LayerBlendMode.Override,
    @EditorName("$LAYER_LANG.mask")
    override val mask: BoneMask = BoneMask.full(),
    @EditorName("$LAYER_LANG.fade_in")
    override val fadeIn: Float = 0f,
    @EditorName("$LAYER_LANG.fade_out")
    override val fadeOut: Float = 0f,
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

    override fun expressions() = buildList {
        add(weight)
        states.forEach { addAll(it.expressions()) }
        transitions.forEach {
            add(it.condition)
            add(it.duration)
        }
    }
}

@Serializable
@SerialName("hollowengine:animator/procedural")
@EditorName("$LAYER_LANG.procedural")
@SchemaType
data class ProceduralLayerSpec(
    @EditorName("$LAYER_LANG.id")
    override val id: String = newAnimationLayerId("procedural"),
    @EditorName("$LAYER_LANG.transforms")
    val transforms: List<ProceduralBoneTransformSpec> = emptyList(),
    @EditorName("$LAYER_LANG.weight")
    override val weight: AnimationExpression = AnimationExpression.ONE,
    @EditorName("$LAYER_LANG.priority")
    override val priority: Int = 0,
    @EditorName("$LAYER_LANG.blend_mode")
    override val blendMode: LayerBlendMode = LayerBlendMode.Additive,
    @EditorName("$LAYER_LANG.mask")
    override val mask: BoneMask = BoneMask.full(),
    @EditorName("$LAYER_LANG.fade_in")
    override val fadeIn: Float = 0f,
    @EditorName("$LAYER_LANG.fade_out")
    override val fadeOut: Float = 0f,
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

    override fun expressions() = buildList {
        add(weight)
        transforms.forEach { transform ->
            listOfNotNull(transform.translation, transform.rotation, transform.scale).forEach {
                add(it.x)
                add(it.y)
                add(it.z)
            }
        }
    }
}

/**
 * One of the controller's states: what the model does while in this state.
 */
@Serializable
abstract class AnimationControllerStateSpec : SchemaCopyable {
    abstract val id: String

    /** The same state under another name. */
    abstract fun withId(id: String): AnimationControllerStateSpec

    /** Every expression this state evaluates, so the animator bakes them all in one pass. */
    open fun expressions(): List<AnimationExpression> = emptyList()

    /** Whether the server has to run this state too. */
    open val runsOnServer: Boolean get() = false
}

/** Whether any state of this animator has to run on the server; see [AnimationControllerStateSpec.runsOnServer]. */
fun Animator.runsOnServer(): Boolean =
    layers.any { layer -> layer is AnimationControllerLayerSpec && layer.states.any { it.runsOnServer } }

/** Plays one clip for as long as the controller stays in the state. */
@Serializable
@SerialName("hollowengine:animator/state/clip")
@SchemaType
data class ClipStateSpec(
    override val id: String,
    val animation: String,
    val playMode: AnimationPlayMode = AnimationPlayMode.Loop,
    val speed: AnimationExpression = AnimationExpression.ONE,
) : AnimationControllerStateSpec() {
    override fun withId(id: String) = copy(id = id)

    override fun expressions() = listOf(speed)
}

@Serializable
@SchemaType
data class AnimationControllerTransitionSpec(
    val from: String = ANY_STATE,
    val to: String,
    val condition: AnimationExpression = AnimationExpression.TRUE,
    val duration: AnimationExpression = AnimationExpression.ZERO,
    val priority: Int = 0,
    val exitTime: Float? = null,
)

@Serializable
@SchemaType
data class ProceduralBoneTransformSpec(
    @EditorName("$LAYER_LANG.bone")
    @EditorBone
    val bone: String,
    @EditorName("$LAYER_LANG.translation")
    val translation: AnimationVectorExpression? = null,
    @EditorName("$LAYER_LANG.rotation")
    val rotation: AnimationVectorExpression? = null,
    @EditorName("$LAYER_LANG.scale")
    val scale: AnimationVectorExpression? = null,
)

@Serializable
@SchemaType
data class BoneMask(
    @EditorName("$LAYER_LANG.mask.includes")
    @EditorBone
    val includes: Set<String> = emptySet(),
    @EditorName("$LAYER_LANG.mask.excludes")
    @EditorBone
    val excludes: Set<String> = emptySet(),
    @EditorName("$LAYER_LANG.mask.scene")
    val includeScene: Boolean = true,
    @EditorName("$LAYER_LANG.mask.scene_x")
    val sceneX: Boolean = true,
    @EditorName("$LAYER_LANG.mask.scene_y")
    val sceneY: Boolean = true,
    @EditorName("$LAYER_LANG.mask.scene_z")
    val sceneZ: Boolean = true,
    @EditorName("$LAYER_LANG.mask.scene_rotation")
    val sceneRotation: Boolean = true,
) {
    companion object {
        fun full() = BoneMask(emptySet(), emptySet())
        fun of(vararg bones: String): BoneMask {
            val includes = linkedSetOf<String>()
            val excludes = linkedSetOf<String>()
            bones.forEach { bone ->
                if (bone.startsWith("!")) excludes += bone.drop(1) else includes += bone
            }
            return BoneMask(includes, excludes)
        }
    }
}

@Serializable
@EditorWidget(EditorWidgets.ANIMATION_EXPRESSION)
@SchemaType
data class AnimationExpression(
    val source: String = "0",
) {
    companion object {
        val ZERO = AnimationExpression("0")
        val ONE = AnimationExpression("1")
        val TRUE = AnimationExpression("true")
        val FALSE = AnimationExpression("false")
    }
}

@Serializable
@SchemaType
data class AnimationVectorExpression(
    val x: AnimationExpression = AnimationExpression.ZERO,
    val y: AnimationExpression = AnimationExpression.ZERO,
    val z: AnimationExpression = AnimationExpression.ZERO,
) {
    companion object {
        val ZERO = AnimationVectorExpression()
        val ONE = AnimationVectorExpression(AnimationExpression.ONE, AnimationExpression.ONE, AnimationExpression.ONE)
    }
}

enum class LayerBlendMode {
    @EditorName("$LAYER_LANG.blend_mode.additive")
    Additive,
    @EditorName("$LAYER_LANG.blend_mode.override")
    Override,
}

enum class AnimationPlayMode {
    @EditorName("$LAYER_LANG.play_mode.once")
    Once,
    @EditorName("$LAYER_LANG.play_mode.loop")
    Loop,
    @EditorName("$LAYER_LANG.play_mode.clamp_forever")
    ClampForever,
    @EditorName("$LAYER_LANG.play_mode.ping_pong")
    PingPong,
}

const val ANY_STATE = "__any__"

fun newAnimationLayerId(prefix: String): String = "$prefix:${UUID.randomUUID()}"

/** Shared binary NBT serialization for `.animator` assets. */
object AnimatorNbt {
    fun read(bytes: ByteArray): Animator {
        val tag = DataInputStream(ByteArrayInputStream(bytes)).use { NbtIo.read(it) }
        return NBTFormat.deserialize(Animator.serializer(), tag)
    }

    fun write(animator: Animator): ByteArray {
        val tag = NBTFormat.serialize(Animator.serializer(), animator)
        return ByteArrayOutputStream().also { tag.save(it) }.toByteArray()
    }
}
