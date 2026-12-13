package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.json.Json
import kotlinx.serialization.KSerializer
import net.minecraft.resources.ResourceLocation
import org.joml.Vector3d
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.models.bedrock.BedrockContext
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.animator.*
import ru.hollowhorizon.hollowengine.client.models.internal.v2.applyRigConstraintsToPose
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeAnimationDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.AnimationComponentKey
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.AnimationTimelineSession
import ru.hollowhorizon.hollowengine.client.ui.inspector.SceneAddressPicker
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentSyncPolicy
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.pose.*
import ru.hollowhorizon.hollowengine.common.utils.math.*
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.*
import kotlin.math.abs
import kotlin.reflect.KClass
import kotlin.test.*
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelScene

class CrossSceneConstraintTest {
    private val registeredIds = ArrayList<ResourceLocation>()

    @BeforeTest
    fun setUp() {
        registerIfMissing(ChildOf.TYPE_ID.rl, ChildOf::class, ChildOf.serializer())
        registerIfMissing(ModelArmature.TYPE_ID, ModelArmature::class, ModelArmature.serializer())
        registerIfMissing("hollowengine:ik_chain".rl, IkChain::class, IkChain.serializer())
    }

    @AfterTest
    fun tearDown() {
        registeredIds.forEach(ComponentDescriptorRegistry::unregisterDescriptor)
        registeredIds.clear()
        ModelPrefabImporter.invalidate()
    }

    private fun <T : Any> registerIfMissing(
        id: ResourceLocation,
        type: KClass<T>,
        serializer: KSerializer<T>,
    ) {
        if (ComponentDescriptorRegistry.descriptorOrNull(id) == null && ComponentDescriptorRegistry.descriptorOrNull(
                type
            ) == null
        ) {
            ComponentDescriptorRegistry.register(
                ComponentDescriptor(id, type, serializer, syncPolicy = ComponentSyncPolicy.SYNC),
            )
            registeredIds += id
        }
    }

    private class TestWorld {
        private val roots = HashMap<UUID, SceneObject>()

        fun context(
            space: () -> SceneWorldSpace = { SceneWorldSpace.IDENTITY },
        ): SceneContext = object : SceneContext by SceneContext.SERVER {
            override fun worldSpace(): SceneWorldSpace = space()
            override fun resolveExternalScene(ownerId: UUID): SceneObject? =
                roots[ownerId]?.takeUnless { it.isRemoved || it.scene.isClosed }
        }

        fun register(root: SceneObject, ownerId: UUID = UUID.randomUUID()): UUID {
            roots[ownerId] = root
            return ownerId
        }

        fun unregister(ownerId: UUID) {
            roots.remove(ownerId)
        }
    }

    private fun assertMatrixNear(expected: Mat4f, actual: Mat4f, eps: Float = 1e-3f) {
        for (row in 0 until 4) {
            for (col in 0 until 4) {
                val e = expected[row, col]
                val a = actual[row, col]
                assertTrue(abs(e - a) <= eps, "Matrix mismatch at [$row,$col]: expected=$e actual=$a")
            }
        }
    }

    @Test
    fun `SceneAddress serializes entity UUID and null owner cleanly in NBT and JSON`() {
        val entityId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val cases = listOf(
            SceneAddress.self("Hand"),
            SceneAddress.external(entityId, "Arm", "Hand"),
        )

        for (address in cases) {
            val tag = NBTFormat.omittingDefaults.serialize(SceneAddress.serializer(), address)
            val fromNbt = NBTFormat.deserialize(SceneAddress.serializer(), tag)
            assertEquals(address, fromNbt)

            val json = Json.encodeToString(SceneAddress.serializer(), address)
            val fromJson = Json.decodeFromString(SceneAddress.serializer(), json)
            assertEquals(address, fromJson)
        }
        assertFalse(cases[0].isExternal)
        assertTrue(cases[1].isExternal)
    }

    @Test
    fun `SceneWorldSpace matrixFrom stays accurate at huge double coordinates`() {
        val spaceA = SceneWorldSpace(
            position = Vector3d(1_000_000.0, 64.0, -2_000_000.0),
            rotation = eulerRotationXyz(Vec3f(0f, 90f, 0f)),
            scale = Vec3f(2f, 2f, 2f),
        )
        val spaceB = SceneWorldSpace(
            position = Vector3d(1_000_004.0, 66.0, -1_999_998.0),
            rotation = eulerRotationXyz(Vec3f(0f, 90f, 0f)),
            scale = Vec3f(2f, 2f, 2f),
        )

        val m = spaceA.matrixFrom(spaceB)
        // World delta = (4, 2, 2); rotated by -90 deg around Y -> (-2, 2, 4); divided by scale 2 -> (-1, 1, 2).
        val originInA = m.transform(MutableVec3f(0f, 0f, 0f), 1f)
        assertEquals(-1f, originInA.x, 1e-4f)
        assertEquals(1f, originInA.y, 1e-4f)
        assertEquals(2f, originInA.z, 1e-4f)
    }

    @Test
    fun `cross-scene ChildOf solves multi-scene chains detects cross-scene cycles and skips missing owners`() {
        val world = TestWorld()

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
        fun armModel(): Model {
            val tip = NodeDefinition(2, "tip", mutableListOf(), TrsTransformF().translate(0f, 1f, 0f))
            val lower = NodeDefinition(1, "lower", mutableListOf(tip), TrsTransformF().translate(0f, 1f, 0f))
            val upper = NodeDefinition(0, "upper", mutableListOf(lower), TrsTransformF())
            tip.parent = lower
            lower.parent = upper
            return Model(0, listOf(ModelScene(listOf(upper))), emptySet())
        }

        val world = TestWorld()

        ModelPrefabImporter.setProvider { armModel() }.use {
            Scene(world.context { SceneWorldSpace(Vector3d(0.0, 0.0, 0.0)) }).use { armScene ->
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
        val world = TestWorld()

        Scene(world.context { SceneWorldSpace(Vector3d(5.0, 0.0, 0.0)) }).use { actorScene ->
            Scene(world.context { SceneWorldSpace(Vector3d(0.0, 0.0, 0.0)) }).use { propScene ->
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
                    override val owner: SceneObject = actorRoot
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
        fun armModel(): Model {
            val tip = NodeDefinition(2, "tip", mutableListOf(), TrsTransformF().translate(0f, 1f, 0f))
            val lower = NodeDefinition(1, "lower", mutableListOf(tip), TrsTransformF().translate(0f, 1f, 0f))
            val upper = NodeDefinition(0, "upper", mutableListOf(lower), TrsTransformF())
            tip.parent = lower
            lower.parent = upper
            return Model(0, listOf(ModelScene(listOf(upper))), emptySet())
        }

        val world = TestWorld()

        ModelPrefabImporter.setProvider { armModel() }.use {
            Scene(world.context { SceneWorldSpace(Vector3d(0.0, 0.0, 0.0)) }).use { actorScene ->
                Scene(world.context { SceneWorldSpace(Vector3d(0.0, 0.0, 0.0)) }).use { mugScene ->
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
        val world = TestWorld()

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
    fun `AnimationScenePlayer animates component enabled state and restores persisted state cleanly`() {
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
            assertFalse(prop.persistedComponentEnabled(childOfId))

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
    fun `AnimationTimelineSession atomic Keep-Pose attach and detach scrub forward and backward with zero jump`() {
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

            val propKey = AnimationComponentKey(listOf(ScenePathSegment("Prop", 1)), childOfId)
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

            evalAt(0.5f)
            assertFalse(prop.componentEnabled(childOfId))
            assertEquals(2f, prop.worldTransform.m03, 1e-3f)

            evalAt(0.999f)
            assertFalse(prop.componentEnabled(childOfId))
            assertEquals(2f, prop.worldTransform.m03, 1e-3f)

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
            session.commit()
            evalAt(2.5f)
            assertTrue(prop.componentEnabled(childOfId))
            assertEquals(8f, prop.worldTransform.m03, 1e-3f)
        }
    }

    @Test
    fun `SceneAddressPicker formats external entity addresses cleanly`() {
        val world = TestWorld()

        Scene(world.context()).use { sceneA ->
            Scene(world.context()).use { sceneB ->
                val rootA = sceneA.create("hero")
                val rootB = sceneB.create("guard")
                val handB = rootB.create("RightHand")

                val entityId = UUID.fromString("12345678-1111-2222-3333-444455556666")
                world.register(rootB, entityId)

                val addr = SceneAddress.external(entityId, "RightHand")
                assertEquals(
                    "[guard] guard / RightHand",
                    SceneAddressPicker.formatDisplay(
                        rootA,
                        addr,
                        noneText = "None",
                        selfSuffix = "self",
                        missingSuffix = "missing",
                    ),
                )

                world.unregister(entityId)
                assertEquals(
                    "[12345678] RightHand (missing)",
                    SceneAddressPicker.formatDisplay(
                        rootA,
                        addr,
                        noneText = "None",
                        selfSuffix = "self",
                        missingSuffix = "missing",
                    ),
                )
                assertSame(handB, rootB.resolveRelative(listOf(ScenePathSegment("RightHand", 1))))
            }
        }
    }

    @Test
    fun `removing or disabling ChildOf immediately restores node transform and notifies mounted models`() {
        val world = TestWorld()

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
                propRoot.setComponentEnabled(childOfId, false, persist = true)
                assertEquals(0f, propRoot.localTransform.translation.x, 1e-4f)
                assertEquals(0.25f, propRoot.localTransform.translation.y, 1e-4f)
                assertTrue(posedNotifications > beforeDisable)

                propRoot.setComponentEnabled(childOfId, true, persist = true)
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
        val world = TestWorld()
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
        val world = TestWorld()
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
        val world = TestWorld()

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
