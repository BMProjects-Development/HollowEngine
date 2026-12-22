package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorExpressionEvaluator
import ru.hollowhorizon.hollowengine.common.animation.ClipCursor
import ru.hollowhorizon.hollowengine.common.animation.SceneAnimationBinding
import ru.hollowhorizon.hollowengine.common.animation.SceneMotionOrigin
import ru.hollowhorizon.hollowengine.common.models.AnimationPlayMode
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneCollision
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import java.util.UUID

/** Interpolate between server reports. Delayed reports never rewind or replay markers. */
internal class CutsceneClock {
    private var confirmed = -1L
    private var elapsed = 0.0

    fun report(ticks: Long) {
        confirmed = maxOf(confirmed, ticks)
    }

    fun advance(deltaTicks: Float): Float {
        if (confirmed < 0L) return 0f
        val previous = elapsed
        elapsed = (previous + deltaTicks).coerceIn(confirmed.toDouble(), confirmed.toDouble() + CutsceneStreams.UPDATE_TICKS)
        return ((elapsed - previous) / ServerCutsceneRun.TICKS_PER_SECOND).toFloat()
    }
}

/** One simulation clock. Camera forecasts may sample the stage but never advance its owners. */
internal class ServerCutsceneRun(
    private val asset: CutsceneAsset,
    private val basis: CutsceneBasis,
    private val loop: Boolean,
    private val resolve: () -> Map<UUID, SceneObject>,
    private val embodied: (Scene) -> Boolean,
    private val publish: (Scene, Boolean) -> Unit,
) : AutoCloseable {
    private val cursor = ClipCursor()
    private val mode = if (loop) AnimationPlayMode.Loop else AnimationPlayMode.Once
    private val expressions = AnimatorEvaluationContext()
    private val origin = SceneMotionOrigin(basis.space, SceneCollision.IGNORE)
    private var actors = resolve()
    private val initial = actors.mapValues { it.value.scene.context.worldSpace() }
    var plan = CutsceneChunkPlan(asset, basis, loop, actors)
        private set
    private var binding: SceneAnimationBinding? = null
    val seconds get() = cursor.time.coerceIn(0f, asset.duration)
    val started get() = binding != null
    var ticks = 0L
        private set
    var result: CutsceneResult? = null
        private set

    fun validate(previous: ServerCutsceneRun?) = plan.prepared.validateReplacement(previous?.binding)

    private fun activate() {
        val next = plan.prepared.activate(stageSampledSeparately = true)
        try {
            next.beginStage(origin, actors.entries.associate { (id, root) -> root.scene to initial.getValue(id) })
            binding = next
        } catch (failure: Exception) {
            next.close()
            throw failure
        }
    }

    private fun place(time: Float) {
        check(result == null)
        if (binding?.isActive != true) {
            if (actors.values.any { it.isRemoved || it.scene.isClosed }) {
                binding?.close()
                plan.close()
                actors = resolve()
                plan = CutsceneChunkPlan(asset, basis, loop, actors)
            } else check(binding == null) { "A participant lost its animation channels" }
            activate()
        }
        val active = checkNotNull(binding)
        active.placeAt(time, embodied = embodied)
        active.stagedScenes.forEach { publish(it, false) }
    }

    fun tick() {
        if (result != null) return
        if (!started) {
            place(0f)
        } else {
            ticks++
            if (asset.animation.hasRules) {
                cursor.advance(asset.animation, 1f / TICKS_PER_SECOND, mode,
                    { AnimatorExpressionEvaluator.condition(it, expressions) }) { _, _, _ -> }
            } else {
                val elapsed = ticks.toDouble() / TICKS_PER_SECOND
                cursor.seek(if (loop) (elapsed % asset.duration).toFloat() else elapsed.toFloat())
            }
            place(seconds)
        }
        if (asset.duration == 0f || !loop && seconds >= asset.duration) finish(CutsceneResult.COMPLETED)
    }

    fun skip() {
        if (result != null) return
        cursor.seek(asset.duration)
        place(asset.duration)
        finish(CutsceneResult.COMPLETED)
    }

    fun finish(reason: CutsceneResult) {
        if (result != null) return
        result = reason
        plan.use {
            val active = binding ?: return@use
            active.close()
            for (scene in active.stagedScenes) {
                if (!scene.isClosed) publish(scene, true)
            }
        }
    }

    override fun close() = finish(CutsceneResult.CANCELLED)

    companion object {
        const val TICKS_PER_SECOND = 20f
    }
}
