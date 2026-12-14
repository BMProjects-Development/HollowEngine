package ru.hollowhorizon.hollowengine.common.scene

import org.joml.Vector3d
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.models.bedrock.BedrockContext
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.animator.*
import ru.hollowhorizon.hollowengine.client.models.internal.v2.applyRigConstraintsToPose
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.attachments.sync.SceneFieldSync
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.pose.*
import ru.hollowhorizon.hollowengine.common.utils.math.*
import java.util.*
import kotlin.math.abs
import kotlin.test.*

class CrossSceneConstraintTest {
    private val types = TestComponentTypes()

    @BeforeTest
    fun setUp() = types.registerConstraints()

    @AfterTest
    fun tearDown() {
        types.close()
        ModelPrefabImporter.invalidate()
    }

    private fun armModel(): Model {
        val tip = NodeDefinition(2, "tip", mutableListOf(), TrsTransformF().translate(0f, 1f, 0f))
        val lower = NodeDefinition(1, "lower", mutableListOf(tip), TrsTransformF().translate(0f, 1f, 0f))
        val upper = NodeDefinition(0, "upper", mutableListOf(lower), TrsTransformF())
        tip.parent = lower
        lower.parent = upper
        return buildModel(upper)
    }

    @Test
    fun `cross-scene ChildOf solves multi-scene chains detects cross-scene cycles and skips missing owners`() {
        val world = TestSceneWorld()

        Scene(world.context { SceneWorldSpace(Vector3d(10.0, 0.0, 0.0)) }).use { sceneA ->
            Scene(world.context { SceneWorldSpace(Vector3d(20.0, 0.0, 0.0)) }).use { sceneB ->
                Scene(world.context { SceneWorldSpace(Vector3d(30.0, 0.0, 0.0)) }).use { sceneC ->
                    val rootA = sceneA.create("actorA")
                    val handA = rootA.create("Hand").apply { localTransform.set(TrsTransformF().translate(1f, 2f, 0f)) }

                    val rootB = sceneB.create("propB")
                    rootB.create("Socket").localTransform.set(TrsTransformF().translate(0f, 1f, 0f))

                    val rootC = sceneC.create("attachmentC")

                    val refA = world.register(rootA)
                    val refB = world.register(rootB)
                    val refC = world.register(rootC)

                    rootB.attach(
                        ChildOf(
                            target = SceneAddress.external(refA, "Hand"),
                            positionOffset = Vec3f(0f, 0.5f, 0f)
                        )
                    )
                    rootC.attach(
                        ChildOf(
                            target = SceneAddress.external(refB, "Socket"),
                            positionOffset = Vec3f(0f, 0f, 2f)
                        )
                    )

                    val report = SceneConstraintSolver.evaluateScenes(listOf(sceneC, sceneB, sceneA))
                    assertFalse(report.hasCycles)
                    assertEquals(2, report.evaluatedCount)

                    assertEquals(-9f, rootB.worldTransform.m03, 1e-4f)
                    assertEquals(2.5f, rootB.worldTransform.m13, 1e-4f)
                    assertEquals(0f, rootB.worldTransform.m23, 1e-4f)

                    assertEquals(-19f, rootC.worldTransform.m03, 1e-4f)
                    assertEquals(3.5f, rootC.worldTransform.m13, 1e-4f)
                    assertEquals(2f, rootC.worldTransform.m23, 1e-4f)

                    val cycleId = handA.attach(ChildOf(target = SceneAddress.external(refC)))
                    val cycleReport = SceneConstraintSolver.evaluateScenes(listOf(sceneA, sceneB, sceneC))
                    assertTrue(cycleReport.hasCycles)
                    handA.detach(cycleId)

                    world.unregister(refA)
                    val missingReport = SceneConstraintSolver.evaluateScenes(listOf(sceneB))
                    assertEquals(0, missingReport.evaluatedCount)
                    assertFalse(missingReport.hasCycles)
                }
            }
        }
    }

    @Test
    fun `cross-scene IkChain reaches a target in another scene and skips gracefully when unloaded`() {
        val world = TestSceneWorld()

        ModelPrefabImporter.setProvider { armModel() }.use {
            Scene(world.context()).use { armScene ->
                Scene(world.context { SceneWorldSpace(Vector3d(1.2, 0.8, 0.0)) }).use { propScene ->
                    val armRoot = armScene.create("arm").apply {
                        setSceneSource(SceneSource("test:cross_ik_arm.glb"))
                    }
                    val upper = checkNotNull(armRoot.resolveAddress(SceneAddress.self("upper")))
                    val lower = checkNotNull(armRoot.resolveAddress(SceneAddress.self("upper", "lower")))
                    val tip = checkNotNull(armRoot.resolveAddress(SceneAddress.self("upper", "lower", "tip")))

                    val propRoot = propScene.create("prop")
                    propRoot.create("Handle").apply { localTransform.set(TrsTransformF().translate(0f, 0.2f, 0f)) }

                    world.register(armRoot)
                    val propRef = world.register(propRoot)

                    val ikTarget = SceneAddress.external(propRef, "Handle")
                    tip.attach(IkChain(bones = 2, target = ikTarget))

                    val poseNodes = listOf(upper, lower, tip)
                    applyRigConstraintsToPose(poseNodes, AnimatorEvaluationContext())

                    assertEquals(1.2f, tip.worldTransform.m03, 0.05f)
                    assertEquals(1.0f, tip.worldTransform.m13, 0.05f)
                    assertEquals(0.0f, tip.worldTransform.m23, 0.05f)

                    world.unregister(propRef)
                    applyRigConstraintsToPose(poseNodes, AnimatorEvaluationContext())
                }
            }
        }
    }

    @Test
    fun `ScenePoseEngine evaluateAll coordinates animation before cross-scene ChildOf regardless of scene order`() {
        val world = TestSceneWorld()

        Scene(world.context { SceneWorldSpace(Vector3d(5.0, 0.0, 0.0)) }).use { actorScene ->
            Scene(world.context()).use { propScene ->
                val actorRoot = actorScene.create("actor")
                val hand = actorRoot.create("Hand")
                val propRoot = propScene.create("prop")

                val actorRef = world.register(actorRoot)
                world.register(propRoot)

                propRoot.attach(ChildOf(target = SceneAddress.external(actorRef, "Hand")))

                val anim = AnimationAsset(
                    duration = 2f,
                    nodes = listOf(
                        NodeAnimationTrack(
                            node = "Hand",
                            property = NodeTrackProperty.POSITION,
                            curves = listOf(
                                TrackCurve(
                                    0,
                                    true,
                                    listOf(CurveKey(0f, 0f, CurveInterpolation.LINEAR), CurveKey(1f, 3f))
                                ),
                                TrackCurve(
                                    1,
                                    true,
                                    listOf(CurveKey(0f, 0f, CurveInterpolation.LINEAR), CurveKey(1f, 4f))
                                ),
                            ),
                            target = SceneAddress.self("Hand"),
                        ),
                    ),
                )
                val driver = actorRoot.poseDriver()
                driver.pipeline.register(
                    "test-anim",
                    poseContributor(
                        PosePriorities.ANIMATOR,
                        isActive = { true },
                        keepsPoseLive = { true }) { target, _ ->
                        val pose = AnimationPose()
                        AnimationNla.sampleAssetInto(
                            anim,
                            pose,
                            target,
                            1.0f,
                            null,
                            BedrockContext.EMPTY,
                            client = false
                        )
                        target.apply(pose, LayerBlendMode.Override, 1f)
                    },
                )
                actorScene.poseEngine.registerAnimator(object : ScenePoseAnimator {
                    override val ownerNode: SceneObject = actorRoot
                    override fun resolveTargetNode(): SceneObject = actorRoot
                    override fun prepareForPose(): SceneObject = actorRoot
                })

                ScenePoseEngine.evaluateAll(
                    scenes = listOf(propScene, actorScene),
                    force = true,
                )

                assertEquals(3f, hand.worldTransform.m03, 1e-4f)
                assertEquals(4f, hand.worldTransform.m13, 1e-4f)
                assertEquals(8f, propRoot.worldTransform.m03, 1e-4f)
                assertEquals(4f, propRoot.worldTransform.m13, 1e-4f)
            }
        }
    }

    @Test
    fun `ScenePoseEngine evaluateAll updates ChildOf attached to an IK-driven hand in post-IK pass`() {
        val world = TestSceneWorld()

        ModelPrefabImporter.setProvider { armModel() }.use {
            Scene(world.context()).use { actorScene ->
                Scene(world.context()).use { mugScene ->
                    Scene(world.context { SceneWorldSpace(Vector3d(1.2, 1.0, 0.0)) }).use { spotScene ->
                        val armRoot = actorScene.create("arm").apply {
                            setSceneSource(SceneSource("test:post_ik_childof_arm.glb"))
                        }
                        val tip = checkNotNull(armRoot.resolveAddress(SceneAddress.self("upper", "lower", "tip")))
                        val mugRoot = mugScene.create("mug")
                        val spotRoot = spotScene.create("spot")

                        val actorRef = world.register(armRoot)
                        world.register(mugRoot)
                        val spotRef = world.register(spotRoot)

                        tip.attach(IkChain(bones = 2, target = SceneAddress.external(spotRef)))
                        mugRoot.attach(
                            ChildOf(
                                target = SceneAddress.external(actorRef, "upper", "lower", "tip"),
                                positionOffset = Vec3f(0f, -0.15f, 0f),
                            ),
                        )

                        ScenePoseEngine.evaluateAll(listOf(mugScene, actorScene, spotScene), force = true)

                        assertEquals(1.2f, tip.worldTransform.m03, 0.05f)
                        assertEquals(1.0f, tip.worldTransform.m13, 0.05f)
                        assertEquals(1.2f, mugRoot.worldTransform.m03, 0.05f)
                        assertEquals(0.85f, mugRoot.worldTransform.m13, 0.05f)
                    }
                }
            }
        }
    }

    @Test
    fun `ChildOfKeepPose attach and detach preserve world transform across scenes`() {
        val world = TestSceneWorld()

        Scene(world.context { SceneWorldSpace(Vector3d(10.0, 0.0, 5.0), eulerRotationXyz(Vec3f(0f, 20f, 0f))) }).use { handScene ->
            Scene(world.context { SceneWorldSpace(Vector3d(8.0, 0.0, 4.0)) }).use { mugScene ->
                val actor = handScene.create("actor")
                val hand = actor.create("Hand").apply {
                    localTransform.set(TrsTransformF().translate(2f, 1.5f, -1f).rotate(35f.deg, Vec3f.Y_AXIS).scale(1.2f))
                }
                val mugParent = mugScene.create("table").apply {
                    localTransform.set(TrsTransformF().translate(0f, 1f, 0f).rotate(15f.deg, Vec3f.Z_AXIS))
                }
                val mug = mugParent.create("mug").apply {
                    localTransform.set(TrsTransformF().translate(1.5f, 0.3f, 2f).rotate(25f.deg, Vec3f.X_AXIS)
                        .scale(Vec3f(0.8f, 1.1f, 0.9f)))
                }

                val handRef = world.register(actor)
                world.register(mugParent)

                val beforeAttachWorld = MutableMat4f().set(mug.worldTransform)
                val targetAddr = SceneAddress.external(handRef, "Hand")
                val childOfId = mug.attach(ChildOf(target = targetAddr), enabled = false)

                assertNotNull(ChildOfKeepPose.applyAttachKeepingPose(mug, childOfId, targetAddr))
                assertTrue(mug.componentEnabled(childOfId))
                assertMatrixNear(beforeAttachWorld, mug.worldTransform)

                hand.localTransform.set(TrsTransformF().set(hand.localTransform).translate(3f, 2f, 1f).rotate(40f.deg, Vec3f.Y_AXIS))
                SceneConstraintSolver.evaluateScenes(listOf(handScene, mugScene))
                val beforeDetachWorld = MutableMat4f().set(mug.worldTransform)
                assertTrue(abs(beforeDetachWorld.m03 - beforeAttachWorld.m03) > 0.5f)

                assertNotNull(ChildOfKeepPose.applyDetachKeepingPose(mug, childOfId))
                assertFalse(mug.componentEnabled(childOfId))
                hand.localTransform.set(TrsTransformF().set(hand.localTransform).translate(-10f, 0f, 0f))
                SceneConstraintSolver.evaluateScenes(listOf(handScene, mugScene))
                assertMatrixNear(beforeDetachWorld, mug.worldTransform)
            }
        }
    }

    @Test
    fun temporaryExternalConstraintDoesNotBakeTheHandIntoPlacementOrLateJoin() {
        val world = TestSceneWorld()
        TestScenePrefab(ChildOf()).use { fixture ->
            Scene(world.context()).use { scene ->
                val actor = scene.create("actor")
                actor.create("hand").localTransform.translate(3f, 4f, 0f)
                val mug = scene.create("mug")
                mug.setSceneSource(fixture.source)
                mug.localTransform.translate(1f, 0f, 0f)
                val saved = assertNotNull(SceneWorldData.write(mug))
                val sync = SceneFieldSync()
                val before = sync.baseline(mug)
                val constraint = ChildOf(target = SceneAddress.external(world.register(actor), "hand"))
                val attach = AnimationSceneOp(PrefabOp.SetComponent(emptyList(), UUID.randomUUID(), encodeComponent(constraint)))
                val pose = AnimationSceneOp(PrefabOp.SetPose(emptyList(), SceneTransformSerializer.writePose(
                    TrsTransformF().translate(8f, 0f, 0f),
                )))
                val player = AnimationScenePlayer()
                for (ops in listOf(listOf(attach), listOf(attach, pose), listOf(pose, attach))) {
                    val animation = AnimationAsset(sceneOps = ops)
                    player.apply(mug, null, listOf(AnimationMoment(animation, 0f, 1f)))
                    SceneConstraintSolver.evaluate(mug)
                    assertEquals(3f, mug.localTransform.translation.x)
                    assertEquals(saved, SceneWorldData.write(mug))
                    assertEquals(before, sync.baseline(mug))
                    assertEquals(4f, mug.localTransform.translation.y)
                    player.clear()
                    assertEquals(1f, mug.localTransform.translation.x)
                    assertEquals(0f, mug.localTransform.translation.y)
                }
            }
        }
    }

    @Test
    fun changingOrLosingABoneTargetRestoresOnlyTheConstrainedBone() {
        Scene(SceneContext.SERVER).use { scene ->
            val actor = scene.create("actor")
            actor.localTransform.translate(10f, 0f, 0f)
            val head = actor.create("head")
            head.localTransform.translate(0f, 2f, 0f)
            val target = actor.create("target")
            target.localTransform.translate(0f, 5f, 0f)
            val link = head.addComponent<ChildOf>()
            link.target = target
            assertEquals(5f, head.localTransform.translation.y)
            link.target = null
            assertEquals(2f, head.localTransform.translation.y)
            link.target = target
            target.enabled = false
            SceneConstraintSolver.evaluate(actor)
            assertEquals(2f, head.localTransform.translation.y)
            assertEquals(10f, actor.localTransform.translation.x)
        }
    }

    @Test
    fun `removing or disabling ChildOf immediately restores node transform and notifies mounted models`() {
        val world = TestSceneWorld()

        Scene(world.context { SceneWorldSpace(Vector3d(10.0, 64.0, 20.0)) }).use { actorScene ->
            Scene(world.context { SceneWorldSpace(Vector3d(8.0, 64.0, 19.0)) }).use { propScene ->
                val actorRoot = actorScene.create("npc")
                actorRoot.create("RightHand").localTransform.set(TrsTransformF().translate(0.5f, 1.5f, 0f))
                val propRoot = propScene.create("mug").apply {
                    localTransform.set(TrsTransformF().translate(0f, 0.25f, 0f))
                }

                val actorId = world.register(actorRoot)
                world.register(propRoot)

                var posedNotifications = 0
                propScene.poseEngine.registerModel(
                    object : ScenePoseModel {
                        override val root: SceneObject = propRoot
                        override val isMounted: Boolean = true
                        override fun prepareInstance() = null
                        override fun onPosed() {
                            posedNotifications++
                        }
                    },
                )

                val childOfId = propRoot.attach(ChildOf(target = SceneAddress.external(actorId, "RightHand")))
                assertEquals(2.5f, propRoot.localTransform.translation.x, 1e-4f)
                assertEquals(1.5f, propRoot.localTransform.translation.y, 1e-4f)

                val beforeDisable = posedNotifications
                propRoot.setComponentEnabled(childOfId, false)
                assertEquals(0f, propRoot.localTransform.translation.x, 1e-4f)
                assertEquals(0.25f, propRoot.localTransform.translation.y, 1e-4f)
                assertTrue(posedNotifications > beforeDisable)

                propRoot.setComponentEnabled(childOfId, true)
                assertEquals(2.5f, propRoot.localTransform.translation.x, 1e-4f)

                val beforeDetach = posedNotifications
                propRoot.detach(childOfId)
                assertEquals(0f, propRoot.localTransform.translation.x, 1e-4f)
                assertEquals(0.25f, propRoot.localTransform.translation.y, 1e-4f)
                assertTrue(posedNotifications > beforeDetach)
            }
        }
    }

    @Test
    fun `applyRootDetachRelocatingHost moves host position, zeroes root translation, preserves rotation and scale`() {
        val world = TestSceneWorld()
        val actorPos = Vector3d(10.0, 64.0, 20.0)
        val propPos = Vector3d(8.0, 64.0, 19.0)

        Scene(world.context { SceneWorldSpace(Vector3d(actorPos)) }).use { actorScene ->
            Scene(world.context { SceneWorldSpace(Vector3d(propPos)) }).use { propScene ->
                val actorRoot = actorScene.create("npc")
                actorRoot.create("RightHand").apply {
                    localTransform.set(TrsTransformF().translate(0.5f, 1.2f, -0.3f).rotate(45f.deg, Vec3f.Y_AXIS))
                }
                val propRoot = propScene.create("mug")

                val actorRef = world.register(actorRoot)
                world.register(propRoot)

                val childOfId = propRoot.attach(
                    ChildOf(
                        target = SceneAddress.external(actorRef, "RightHand"),
                        positionOffset = Vec3f(0.1f, -0.2f, 0.0f),
                        scaleOffset = Vec3f(1.5f, 1.5f, 1.5f),
                    ),
                )

                SceneConstraintSolver.evaluateScenes(listOf(actorScene, propScene))
                val worldBefore = MutableMat4f().set(propRoot.worldTransform)
                val worldBeforePos = Vector3d(
                    propPos.x + worldBefore.m03.toDouble(),
                    propPos.y + worldBefore.m13.toDouble(),
                    propPos.z + worldBefore.m23.toDouble(),
                )

                val remaining =
                    ChildOfKeepPose.applyRootDetachRelocatingHost(propRoot, childOfId, remove = true) { delta ->
                        propPos.add(delta.x.toDouble(), delta.y.toDouble(), delta.z.toDouble())
                    }
                assertNotNull(remaining)
                assertNull(propRoot.component(childOfId))

                assertEquals(worldBeforePos.x, propPos.x, 1e-4)
                assertEquals(worldBeforePos.y, propPos.y, 1e-4)
                assertEquals(worldBeforePos.z, propPos.z, 1e-4)
                assertEquals(0f, propRoot.localTransform.translation.x, 1e-5f)
                assertEquals(0f, propRoot.localTransform.translation.y, 1e-5f)
                assertEquals(0f, propRoot.localTransform.translation.z, 1e-5f)
                assertEquals(1.5f, propRoot.localTransform.scale.x, 1e-4f)
                assertEquals(1.5f, propRoot.localTransform.scale.y, 1e-4f)
                assertEquals(1.5f, propRoot.localTransform.scale.z, 1e-4f)

                assertEquals(worldBefore.m00, propRoot.worldTransform.m00, 1e-3f)
                assertEquals(worldBefore.m02, propRoot.worldTransform.m02, 1e-3f)
                assertEquals(worldBefore.m20, propRoot.worldTransform.m20, 1e-3f)
                assertEquals(worldBefore.m22, propRoot.worldTransform.m22, 1e-3f)
            }
        }
    }

    @Test
    fun `applyRootDetachRelocatingHost leaves an identity pose when remaining pose is identity`() {
        val world = TestSceneWorld()
        val targetPos = Vector3d(12.5, 65.0, -4.25)
        val propPos = Vector3d(10.0, 64.0, -4.0)

        Scene(world.context { SceneWorldSpace(Vector3d(targetPos)) }).use { targetScene ->
            Scene(world.context { SceneWorldSpace(Vector3d(propPos)) }).use { propScene ->
                val targetRoot = targetScene.create("barrel")
                val propRoot = propScene.create("mug")

                val targetRef = world.register(targetRoot)
                world.register(propRoot)

                val childOfId = propRoot.attach(ChildOf(target = SceneAddress.external(targetRef)))
                SceneConstraintSolver.evaluateScenes(listOf(targetScene, propScene))

                ChildOfKeepPose.applyRootDetachRelocatingHost(propRoot, childOfId, remove = false) { delta ->
                    propPos.add(delta.x.toDouble(), delta.y.toDouble(), delta.z.toDouble())
                }

                assertFalse(propRoot.componentEnabled(childOfId))
                assertTrue(propRoot.localTransform.hasIdentityPose())
                assertEquals(targetPos.x, propPos.x, 1e-4)
                assertEquals(targetPos.y, propPos.y, 1e-4)
                assertEquals(targetPos.z, propPos.z, 1e-4)
            }
        }
    }

    @Test
    fun `ScenePoseEngine evaluateAll notifies mounted models on constrained scenes even when frame already posed`() {
        val world = TestSceneWorld()

        Scene(world.context()).use { actorScene ->
            Scene(world.context()).use { propScene ->
                val actorRoot = actorScene.create("npc")
                val hand = actorRoot.create("Hand")
                val propRoot = propScene.create("mug")

                val actorRef = world.register(actorRoot)
                world.register(propRoot)

                propRoot.attach(ChildOf(target = SceneAddress.external(actorRef, "Hand")))

                var posedNotifications = 0
                propScene.poseEngine.registerModel(
                    object : ScenePoseModel {
                        override val root: SceneObject = propRoot
                        override val isMounted: Boolean = true
                        override fun prepareInstance() = null
                        override fun onPosed() {
                            posedNotifications++
                        }
                    },
                )

                ScenePoseEngine.evaluateAll(listOf(actorScene, propScene), frame = 42L)
                val afterFirst = posedNotifications
                assertTrue(afterFirst >= 1)

                hand.localTransform.translate(2f, 1f, 0f)
                ScenePoseEngine.evaluateAll(listOf(actorScene, propScene), frame = 42L)

                assertEquals(2f, propRoot.worldTransform.m03, 1e-4f)
                assertEquals(1f, propRoot.worldTransform.m13, 1e-4f)
                assertTrue(
                    posedNotifications > afterFirst,
                    "StaticSubmissions poseVersion must bump after constraint solve"
                )
            }
        }
    }
}
