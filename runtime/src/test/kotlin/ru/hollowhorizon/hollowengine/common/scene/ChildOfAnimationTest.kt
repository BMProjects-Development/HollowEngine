package ru.hollowhorizon.hollowengine.common.scene

import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.models.bedrock.BedrockContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeAnimationDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.AnimationComponentKey
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.AnimationTimelineSession
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.utils.math.*
import ru.hollowhorizon.hollowengine.common.utils.rl
import kotlin.test.*

class ChildOfAnimationTest {
    private val types = TestComponentTypes()

    @BeforeTest
    fun setUp() = types.register(ChildOf.TYPE_ID.rl, ChildOf::class, synced = true)

    @AfterTest
    fun tearDown() = types.close()

    @Test
    fun `playback restores the original component enabled state on rewind and clear`() {
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("root")
            val target = root.create("Hand").apply { localTransform.set(TrsTransformF().translate(4f, 0f, 0f)) }
            val prop = root.create("Prop").apply { localTransform.set(TrsTransformF().translate(1f, 0f, 0f)) }
            val childOfId = prop.attach(ChildOf(target = prop.targetAddressOf(target)), enabled = false)

            val anim = AnimationAsset(
                duration = 3f,
                properties = listOf(
                    PropertyAnimationTrack(
                        target = SceneAddress.self("Prop"),
                        componentId = childOfId,
                        property = ComponentFields.ENABLED_PROPERTY,
                        curves = listOf(
                            TrackCurve(
                                channel = 0,
                                visible = true,
                                keys = listOf(
                                    CurveKey(0f, 0f, CurveInterpolation.CONSTANT),
                                    CurveKey(1f, 1f, CurveInterpolation.CONSTANT),
                                    CurveKey(2f, 0f, CurveInterpolation.CONSTANT),
                                ),
                            ),
                        ),
                    ),
                ),
            )

            val player = AnimationScenePlayer()
            val poseTarget = PoseTarget.forHierarchy(root)

            player.apply(root, poseTarget, listOf(AnimationMoment(anim, 0.5f, 1f)))
            assertFalse(prop.componentEnabled(childOfId))

            player.apply(root, poseTarget, listOf(AnimationMoment(anim, 1.5f, 1f)))
            assertTrue(prop.componentEnabled(childOfId))

            player.apply(root, poseTarget, listOf(AnimationMoment(anim, 2.5f, 1f)))
            assertFalse(prop.componentEnabled(childOfId))

            player.apply(root, poseTarget, listOf(AnimationMoment(anim, 1.5f, 1f)))
            assertTrue(prop.componentEnabled(childOfId))
            player.clear()
            assertFalse(prop.componentEnabled(childOfId))
            assertFalse(player.isActive)
        }
    }

    @Test
    fun `attaching and detaching at the playhead preserves the world pose in both directions`() {
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("root")
            val hand = root.create("Hand").apply { localTransform.set(TrsTransformF().translate(0f, 1f, 0f)) }
            val prop = root.create("Prop").apply { localTransform.set(TrsTransformF().translate(2f, 0f, 0f)) }
            val handAddr = prop.targetAddressOf(hand)
            val childOfId = prop.attach(ChildOf(target = handAddr), enabled = false)

            val initialAnim = AnimationAsset(
                duration = 4f,
                nodes = listOf(
                    NodeAnimationTrack(
                        node = "Hand",
                        property = NodeTrackProperty.POSITION,
                        curves = listOf(
                            TrackCurve(
                                channel = 0,
                                visible = true,
                                keys = listOf(
                                    CurveKey(0f, 0f, CurveInterpolation.LINEAR),
                                    CurveKey(1f, 2f, CurveInterpolation.LINEAR),
                                    CurveKey(2f, 6f, CurveInterpolation.LINEAR),
                                    CurveKey(3f, 10f, CurveInterpolation.LINEAR),
                                ),
                            ),
                        ),
                        target = SceneAddress.self("Hand"),
                    ),
                ),
            )
            val doc = HollowIdeAnimationDocument(AnimationFormat.write(initialAnim))
            val session = AnimationTimelineSession(doc, sceneRoot = { root })
            session.sync(root)
            session.timeline.isRecording = true

            val propKey = AnimationComponentKey(listOf("Prop"), childOfId)
            val poseTarget = PoseTarget.forHierarchy(root)
            val player = AnimationScenePlayer()

            fun evalAt(t: Float) {
                poseTarget.resetPose()
                val pose = AnimationPose()
                AnimationNla.sampleAssetInto(
                    doc.animation,
                    pose,
                    poseTarget,
                    t,
                    null,
                    BedrockContext.EMPTY,
                    client = false,
                )
                poseTarget.apply(pose, LayerBlendMode.Override, 1f)
                player.apply(root, poseTarget, listOf(AnimationMoment(doc.animation, t, 1f)))
                SceneConstraintSolver.evaluateScene(scene)
            }

            session.timeline.applyCurrentTime(1.0f)
            evalAt(1.0f)
            val worldBeforeAttach = MutableMat4f().set(prop.worldTransform)
            val attachEntry = checkNotNull(session.componentEntry(propKey))
            assertTrue(session.attachChildOfKeepingPose(prop, propKey, attachEntry, handAddr))

            val enabledTrack = doc.animation.properties.first { it.property == ComponentFields.ENABLED_PROPERTY }
            assertTrue(enabledTrack.curves.single().keys.all { it.interpolation == CurveInterpolation.CONSTANT })

            evalAt(1.0f)
            assertMatrixNear(worldBeforeAttach, prop.worldTransform)

            session.timeline.applyCurrentTime(2.0f)
            evalAt(2.0f)
            assertEquals(6f, prop.worldTransform.m03, 1e-3f)
            val worldBeforeDetach = MutableMat4f().set(prop.worldTransform)
            val detachEntry = checkNotNull(session.componentEntry(propKey))
            assertTrue(session.detachChildOfKeepingPose(prop, propKey, detachEntry))

            for (time in listOf(0.5f, 0.999f)) {
                evalAt(time)
                assertFalse(prop.componentEnabled(childOfId))
                assertEquals(2f, prop.worldTransform.m03, 1e-3f)
            }

            evalAt(1.0f)
            assertTrue(prop.componentEnabled(childOfId))
            assertMatrixNear(worldBeforeAttach, prop.worldTransform)

            evalAt(1.5f)
            assertTrue(prop.componentEnabled(childOfId))
            assertEquals(4f, prop.worldTransform.m03, 1e-3f)

            evalAt(2.0f)
            assertFalse(prop.componentEnabled(childOfId))
            assertMatrixNear(worldBeforeDetach, prop.worldTransform)

            evalAt(2.8f)
            assertFalse(prop.componentEnabled(childOfId))
            assertMatrixNear(worldBeforeDetach, prop.worldTransform)

            evalAt(1.5f)
            assertTrue(prop.componentEnabled(childOfId))
            assertEquals(4f, prop.worldTransform.m03, 1e-3f)

            evalAt(0.5f)
            assertFalse(prop.componentEnabled(childOfId))
            assertEquals(2f, prop.worldTransform.m03, 1e-3f)

            assertTrue(doc.history.canUndo)
            doc.history.undo()
            evalAt(2.5f)
            assertTrue(prop.componentEnabled(childOfId))
            assertEquals(8f, prop.worldTransform.m03, 1e-3f)
        }
    }
}
