package ru.hollowhorizon.hollowengine.common.animation

import ru.hollowhorizon.hollowengine.client.models.internal.animations.AuthoredAnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.ClipLayer
import ru.hollowhorizon.hollowengine.client.models.internal.animator.ModelAnimator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PosePriorities
import ru.hollowhorizon.hollowengine.client.models.internal.animator.poseContributor
import ru.hollowhorizon.hollowengine.common.models.ClipAnimationLayerSpec
import ru.hollowhorizon.hollowengine.common.playback.TimelineEvent
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.*
import kotlin.test.*

class SceneAnimationSampleTest {
    @Test
    fun `explicit pose agrees with gameplay without advancing bound layer clocks`() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val stage = scene.create("stage")
            val actor = stage.create("actor")
            val child = "test:pose/child.anim"
            val parent = "test:pose/parent.anim"
            AnimationAssets.put(child, AnimationAsset(nodes = listOf(
                NodeAnimationTrack("actor", NodeTrackProperty.POSITION, listOf(TrackCurve(keys = listOf(
                    CurveKey(0f, 0f, CurveInterpolation.LINEAR), CurveKey(1f, 8f),
                )))),
            )))
            val asset = AnimationAsset(
                events = listOf(TimelineEvent(0.25f, "jump")),
                clips = listOf(AnimationClipPlacement(clip = child, start = 0.125f, speed = 2f, length = 0.75f)),
            )
            AnimationAssets.put(parent, asset)
            val driver = stage.poseDriver()
            val layer = ClipLayer(ClipAnimationLayerSpec(animation = parent))
            val bound = ModelAnimator().apply { add(layer) }
            driver.pipeline.register(bound, bound.asContributor(PosePriorities.ANIMATOR))
            fun tick(ticks: Float) = scene.evaluatePoses(extraTargets = listOf(stage)) {
                AnimatorEvaluationContext().also { it.time = ticks }
            }
            tick(0f)
            tick(7.5f)
            val live = actor.localTransform.translation.x
            assertEquals(4f, live, 1e-4f)
            val clip = AuthoredAnimationClip(parent, asset)
            driver.pipeline.register(this, poseContributor(PosePriorities.PROCEDURAL) { _, context ->
                if (context.sceneSample != null) {
                    assertEquals(0f, context.deltaTime)
                    assertEquals(context.sceneSample!!.seconds, context.anim_time)
                    assertEquals(context.anim_time, context.life_time, 1e-5f)
                    assertEquals(2, context.animations.size)
                }
            })
            for (time in listOf(0.5f, 0.375f, 0.375f)) {
                SceneAnimationSample(stage, clip, time).evaluate()
                assertEquals(0.375f, layer.time, 1e-5f)
            }
            assertEquals(live, actor.localTransform.translation.x, 1e-5f)
            tick(10f)
            assertEquals(0.5f, layer.time, 1e-5f)
            assertEquals(6f, actor.localTransform.translation.x, 1e-5f)
        }
    }
}
