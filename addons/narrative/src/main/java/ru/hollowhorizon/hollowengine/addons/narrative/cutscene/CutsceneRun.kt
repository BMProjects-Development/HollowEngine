package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorExpressionEvaluator
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.SceneAnimationPlayback
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.scene.SceneTransformParent
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import java.util.UUID

enum class CutsceneResult { COMPLETED, CANCELLED, REPLACED, FAILED }

/** One isolated client timeline. Only its owner advances time, never an individual view. */
class CutsceneRun(
    val path: String,
    val asset: CutsceneAsset,
    val loop: Boolean = false,
    val anchor: CutsceneAnchor = CutsceneAnchor.WHERE_RECORDED,
    context: SceneContext = ClientSceneContext(),
    location: CutsceneLocation? = null,
) : AutoCloseable {
    val id: UUID = UUID.randomUUID()
    val placement: CutsceneBasis = resolvePlacement(asset.placement, location, anchor, path)
    private val parent = object : SceneTransformParent {
        override val matrix = MutableMat4f().translate(placement.x.toFloat(), placement.y.toFloat(), placement.z.toFloat())
            .rotate(placement.rotation)
        override val version = 0
    }
    private val scene = Scene(context, parent)
    val root = scene.create("cutscene")
    private val playback = SceneAnimationPlayback()
    private val views = mutableSetOf<CutsceneView>()
    private val expressions = AnimatorEvaluationContext()
    private var entering = true
    var seconds = 0f
        private set
    var speed = 1f
        set(value) {
            require(value.isFinite() && value >= 0f)
            field = value
        }
    var paused = false
    var result: CutsceneResult? = null
        private set

    init {
        try {
            require(context.side == LogicalSide.CLIENT)
            asset.scene.applyTo(root)
            sample(0f)
        } catch (failure: Exception) {
            runCatching { finish(CutsceneResult.FAILED) }.exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }
    }

    /** Preview windows never suppress the player's HUD. */
    fun openView(gameHud: Boolean = false): CutsceneView {
        check(result == null)
        return CutsceneView(this, gameHud, views::remove).also(views::add)
    }

    fun seek(time: Float) {
        check(result == null)
        require(time.isFinite())
        entering = true
        sample(time.coerceIn(0f, asset.duration))
    }

    fun advance(deltaSeconds: Float) {
        require(deltaSeconds.isFinite() && deltaSeconds >= 0f)
        if (result != null || paused || speed == 0f) return
        val duration = asset.duration
        if (duration == 0f) return finish(CutsceneResult.COMPLETED)
        val delta = speed * deltaSeconds
        require(delta.isFinite())
        if (delta == 0f) return
        val clip = asset.animation
        fun advanceFrom(start: Float, by: Float, enter: Boolean) =
            clip.advance(start, by, enter, { AnimatorExpressionEvaluator.condition(it, expressions) }).time
        var next = advanceFrom(seconds, delta, entering)
        entering = false
        if (next >= duration) {
            if (!loop) {
                seconds = duration
                return finish(CutsceneResult.COMPLETED)
            }
            next = advanceFrom(0f, next % duration, true)
        }
        sample(next.coerceIn(0f, duration))
    }

    private fun sample(time: Float) {
        playback.seek(root, asset.animation, time)
        seconds = time
        views.forEach { it.publish() }
    }

    internal fun finish(reason: CutsceneResult) {
        if (result != null) return
        result = reason
        scene.use {
            playback.use {
                views.toList().forEach(CutsceneView::close)
            }
        }
    }

    override fun close() = finish(CutsceneResult.CANCELLED)
}

private fun resolvePlacement(
    placement: CutscenePlacement, location: CutsceneLocation?, anchor: CutsceneAnchor, path: String,
): CutsceneBasis {
    val result = placement.resolve(location)
    val authored = requireNotNull(result.basis) {
        "Cannot place $path: ${result.problem} (${placement.reference?.uuid ?: placement.dimension})"
    }
    return if (placement.reference != null || anchor.kind == CutsceneAnchorKind.WORLD) authored
        else CutsceneBasis.from(CutsceneAnchors.resolve(CutsceneOrigin(), anchor))
}
