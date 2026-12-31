package ru.hollowhorizon.hollowengine.client.vfx

import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.animationDeclarations
import ru.hollowhorizon.hollowengine.client.models.internal.animator.animationLanguage
import ru.hollowhorizon.hollowengine.common.utils.expressions.*
import kotlin.random.Random

/**
 * What an effect expression can see.
 */
class VfxEvalContext : AnimatorEvaluationContext() {
    /** Random source of the emitter, so a seeded effect stays reproducible. */
    var rng: Random = Random.Default

    var age: Float = 0f
    var lifetime: Float = 1f

    /** Age over lifetime, 0 to 1. */
    var progress: Float = 0f

    var positionX: Float = 0f
    var positionY: Float = 0f
    var positionZ: Float = 0f

    var velocityX: Float = 0f
    var velocityY: Float = 0f
    var velocityZ: Float = 0f
    var speed: Float = 0f

    /** A number fixed when the particle was born, for per-particle variation that does not flicker. */
    var particleRandom: Float = 0f

    /** The index of the particle in its emitter, which is also its spawn order. */
    var particleIndex: Float = 0f

    /** The [particleRandom] of the particle a sub-emitter spawned this one from; 0 for any other. */
    var parentRandom: Float = 0f

    var emitterAge: Float = 0f
    var emitterCount: Float = 0f
    var effectTime: Float
        get() = channelTime
        set(value) {
            channelTime = value
            channelElapsed = value
            time = value * 20f
        }

    /** Blocks from the camera to the node reading the value. */
    var cameraDistance: Float = 0f

    /** Takes every input of [other]; the variables stay this context's own. */
    fun copyInputs(other: VfxEvalContext) {
        rng = other.rng
        age = other.age
        lifetime = other.lifetime
        progress = other.progress
        positionX = other.positionX
        positionY = other.positionY
        positionZ = other.positionZ
        velocityX = other.velocityX
        velocityY = other.velocityY
        velocityZ = other.velocityZ
        speed = other.speed
        particleRandom = other.particleRandom
        particleIndex = other.particleIndex
        parentRandom = other.parentRandom
        emitterAge = other.emitterAge
        emitterCount = other.emitterCount
        effectTime = other.effectTime
        partialTick = other.partialTick
        gameTime = other.gameTime
        cameraDistance = other.cameraDistance
        data = other.data
    }
}

val VfxDeclarations: Declarations<VfxEvalContext> = Declarations {
    val particle = struct<VfxEvalContext>("particle") {
        float("age") { it.age }
        float("lifetime") { it.lifetime }
        float("progress", alias = "t") { it.progress }
        float("x") { it.positionX }
        float("y") { it.positionY }
        float("z") { it.positionZ }
        float("velocity_x", alias = "vx") { it.velocityX }
        float("velocity_y", alias = "vy") { it.velocityY }
        float("velocity_z", alias = "vz") { it.velocityZ }
        float("speed") { it.speed }
        float("random") { it.particleRandom }
        float("index") { it.particleIndex }
        float("parent_random") { it.parentRandom }
    }

    val emitter = struct<VfxEvalContext>("emitter") {
        float("age") { it.emitterAge }
        float("count") { it.emitterCount }
        float("time") { it.effectTime }
        float("partial_tick") { it.partialTick }
        float("game_time") { it.gameTime }
        float("random") { it.rng.nextFloat() }
    }

    val node = struct<VfxEvalContext>("node") {
        float("camera_distance") { it.cameraDistance }
    }

    property("particle", particle, alias = "p") { it }
    property("emitter", emitter, alias = "e") { it }
    property("node", node, alias = "n") { it }
}

/** Effects add particle, emitter and camera inputs to the normal animation language. */
val VfxExpressionLanguage = animationLanguage(animationDeclarations<VfxEvalContext>() + VfxDeclarations)

/**
 * Every expression of one `.vfx` file, compiled together.
 */
class VfxExpressions private constructor(private val unit: CompiledUnit<VfxEvalContext>?) {
    fun float(source: String, default: Float = 0f): (VfxEvalContext) -> Float {
        val unit = unit ?: return { default }
        val compiled = unit.float(source, default)
        return compiled::eval
    }

    companion object {
        val EMPTY = VfxExpressions(null)

        private val cache = HashMap<List<String>, VfxExpressions>()

        fun compile(sources: Collection<String>, name: String): VfxExpressions {
            val wanted = sources.filter { it.isNotBlank() }.distinct().sorted()
            if (wanted.isEmpty()) return EMPTY

            cache[wanted]?.let { return it }

            val unit = VfxExpressionLanguage.compile(wanted)
            unit.diagnostics.forEach { HollowEngine.LOGGER.warn("Effect {}: {}", name, it) }

            if (cache.size >= CACHE_LIMIT) cache.clear()
            return VfxExpressions(unit).also { cache[wanted] = it }
        }

        private const val CACHE_LIMIT = 64
    }
}
