package ru.hollowhorizon.hollowengine.common.scene.pose

import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget
import ru.hollowhorizon.hollowengine.client.models.internal.animator.sampleAt
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.common.animation.SceneMotion
import ru.hollowhorizon.hollowengine.common.animation.AnimationTransition
import ru.hollowhorizon.hollowengine.common.animation.SceneTrajectory
import ru.hollowhorizon.hollowengine.common.scene.SceneMotionPreview
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.LayerBlendMode
import ru.hollowhorizon.hollowengine.common.scene.SceneObject

/** An explicit frame of an owned subtree. Nested models use the root's NLA instead of advancing their own animators. */
class SceneAnimationSample(
    val root: SceneObject,
    private val animation: AnimationClip,
    seconds: Float,
    private val data: Map<String, Float> = emptyMap(),
    private val transition: AnimationTransition? = null,
    internal val elapsed: Float = seconds,
) {
    val seconds = seconds.coerceIn(0f, animation.duration)
    val client = root.scene.context.side == LogicalSide.CLIENT

    internal fun context() = AnimatorEvaluationContext().also { it.sample(this, data) }

    fun evaluate() {
        if (root.isRemoved || root.scene.isClosed) return
        root.scene.evaluatePoses(scopeRoot = root, extraTargets = listOf(root)) {
            // The engine prepares all participants before applying any of their moments.
            context()
        }
    }

    internal fun apply(target: PoseTarget, context: AnimatorEvaluationContext) {
        (root.scene.transformParent as? SceneMotionPreview)?.let { preview ->
            val motion = animation.asset?.let { SceneTrajectory(target, client, context).sample(it, seconds) } ?: SceneMotion.NONE
            preview.show(transition?.motion(motion) ?: motion)
        }
        val pose = animation.sampleAt(target, context, seconds, target.poseNodesByIndex.keys, 1f, elapsed = elapsed)
        target.apply(transition?.sample(root, pose, context.animations) ?: pose, LayerBlendMode.Override, 1f)
    }
}
