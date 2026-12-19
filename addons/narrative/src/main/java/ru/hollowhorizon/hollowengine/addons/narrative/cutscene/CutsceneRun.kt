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
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.deg
import java.util.UUID

enum class CutsceneResult { COMPLETED, CANCELLED, REPLACED, FAILED }

/** One isolated client timeline. Only its owner advances time, never an individual view. */
class CutsceneRun(
    val path: String,
    val asset: CutsceneAsset,
    val loop: Boolean = false,
    val anchor: CutsceneAnchor = CutsceneAnchor.WHERE_RECORDED,
    context: SceneContext = ClientSceneContext(),
) : AutoCloseable {
    val id: UUID = UUID.randomUUID()
    private val parent = object : SceneTransformParent {
        override val matrix = MutableMat4f()
        override var version = 0
    }
    private val scene = Scene(context, parent)
    val root = scene.create("cutscene")
    private val playback = SceneAnimationPlayback()
    private val views = mutableSetOf<CutsceneView>()
    private val expressions = AnimatorEvaluationContext()
    private var entering = true
    var placement = CutsceneFrame.IDENTITY
        private set(next) {
            if (field.origin == next.origin && field.yaw == next.yaw) return
            field = next
            parent.matrix.setIdentity().translate(next.origin).rotate((-next.yaw).deg, Vec3f.Y_AXIS)
            parent.version++
        }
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
            placement = CutsceneAnchors.resolve(CutsceneOrigin(), anchor)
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
        if (CutsceneAnchors.follows(anchor)) placement = CutsceneAnchors.resolve(CutsceneOrigin(), anchor)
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
