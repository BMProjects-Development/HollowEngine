package ru.hollowhorizon.hollowengine.common.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.nbt.NbtIo
import ru.hollowhorizon.hollowengine.api.schema.SchemaCopyable
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.utils.nbt.save
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.util.*
import ru.hollowhorizon.hollowengine.generated.Lang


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
@EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.CLIP)
@SchemaType
data class ClipAnimationLayerSpec(
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.ID)
    override val id: String = newAnimationLayerId("clip"),
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.ANIMATION)
    @EditorAsset("anim")
    val animation: String,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.PLAY_MODE)
    val playMode: AnimationPlayMode = AnimationPlayMode.Once,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.SPEED)
    val speed: AnimationExpression = AnimationExpression.ONE,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.WEIGHT)
    override val weight: AnimationExpression = AnimationExpression.ONE,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.PRIORITY)
    override val priority: Int = 0,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.BLEND_MODE)
    override val blendMode: LayerBlendMode = LayerBlendMode.Override,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.MASK)
    override val mask: BoneMask = BoneMask.full(),
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.FADE_IN)
    override val fadeIn: Float = 0f,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.FADE_OUT)
    override val fadeOut: Float = 0f,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.REFERENCE_POSE)
    @EditorAsset("anim")
    val referencePose: String? = null,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.REMOVE_ON_END)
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
}

@Serializable
@SerialName("hollowengine:animator/controller")
@EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.CONTROLLER)
@SchemaType
data class AnimationControllerLayerSpec(
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.ID)
    override val id: String = newAnimationLayerId("controller"),
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.STATES)
    val states: List<AnimationControllerStateSpec> = emptyList(),
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.TRANSITIONS)
    val transitions: List<AnimationControllerTransitionSpec> = emptyList(),
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.ENTRY_STATE)
    val entryState: String? = states.firstOrNull()?.id,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.WEIGHT)
    override val weight: AnimationExpression = AnimationExpression.ONE,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.PRIORITY)
    override val priority: Int = 0,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.BLEND_MODE)
    override val blendMode: LayerBlendMode = LayerBlendMode.Override,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.MASK)
    override val mask: BoneMask = BoneMask.full(),
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.FADE_IN)
    override val fadeIn: Float = 0f,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.FADE_OUT)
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
data class BoneMask(
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.Mask.INCLUDES)
    @EditorBone
    val includes: Set<String> = emptySet(),
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.Mask.EXCLUDES)
    @EditorBone
    val excludes: Set<String> = emptySet(),
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.Mask.SCENE)
    val includeScene: Boolean = true,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.Mask.SCENE_X)
    val sceneX: Boolean = true,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.Mask.SCENE_Y)
    val sceneY: Boolean = true,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.Mask.SCENE_Z)
    val sceneZ: Boolean = true,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.Mask.SCENE_ROTATION)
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

enum class LayerBlendMode {
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.BlendMode.ADDITIVE)
    Additive,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.BlendMode.OVERRIDE)
    Override,
}

enum class AnimationPlayMode {
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.PlayMode.ONCE)
    Once,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.PlayMode.LOOP)
    Loop,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.PlayMode.CLAMP_FOREVER)
    ClampForever,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Animator.Layer.PlayMode.PING_PONG)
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
