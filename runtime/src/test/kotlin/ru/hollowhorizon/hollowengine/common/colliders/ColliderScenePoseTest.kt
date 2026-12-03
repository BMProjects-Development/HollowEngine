package ru.hollowhorizon.hollowengine.common.colliders

import kotlinx.coroutines.flow.MutableStateFlow
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.v2.applyRigConstraintsToPose
import ru.hollowhorizon.hollowengine.client.models.internal.v2.walkPoseNodes
import ru.hollowhorizon.hollowengine.client.models.renderModel
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.mountModelFlow
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.animation.AnimationAssets
import ru.hollowhorizon.hollowengine.common.animation.AnimationSceneOp
import ru.hollowhorizon.hollowengine.common.animation.AnimationWindow
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentSyncPolicy
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.deg
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.*
import kotlin.math.abs
import kotlin.test.*
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelScene
import ru.hollowhorizon.hollowengine.common.models.Mesh as MeshComponent

class ColliderScenePoseTest {
    private val descriptors = listOf(
        ComponentDescriptor("test:col_pose_collider".rl, Collider::class, Collider.serializer()),
        ComponentDescriptor("test:col_pose_ik".rl, IkChain::class, IkChain.serializer()),
        ComponentDescriptor("test:col_pose_mesh".rl, MeshComponent::class, MeshComponent.serializer()),
        ComponentDescriptor(ModelArmature.TYPE_ID, ModelArmature::class, ModelArmature.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
        ComponentDescriptor("test:col_pose_animator".rl, AnimatorComponent::class, AnimatorComponent.serializer()),
    )
    private val registered = ArrayList<ResourceLocation>()

    @BeforeTest
    fun setUp() {
        for (descriptor in descriptors) {
            if (ComponentDescriptorRegistry.descriptorOrNull(descriptor.id) == null && ComponentDescriptorRegistry.descriptorOrNull(
                    descriptor.value
                ) == null
            ) {
                ComponentDescriptorRegistry.register(descriptor)
                registered += descriptor.id
            }
        }
    }

    @AfterTest
    fun tearDown() {
        ModelPrefabImporter.invalidate()
        registered.forEach(ComponentDescriptorRegistry::unregisterDescriptor)
        registered.clear()
    }

    @Test
    fun `nested scene model collider matrix matches renderer with rotation and scale`() {
        val outerNode = NodeDefinition(0, "hand", mutableListOf(), TrsTransformF().apply {
            translate(1f, 2f, 0f)
            rotate(35f.deg, Vec3f.Y_AXIS)
        })
        val innerNode = NodeDefinition(0, "blade", mutableListOf(), TrsTransformF().translate(0f, 0f, 1f))
        val outer = Model(0, listOf(ModelScene(listOf(outerNode))), emptySet())
        val inner = Model(0, listOf(ModelScene(listOf(innerNode))), emptySet())
        val models = mapOf("test:outer.glb" to outer, "test:sword.glb" to inner)
        ModelPrefabImporter.setProvider(ModelAssetProvider { models[it.toString()] }).use {
            Scene(object : SceneContext {
                override val side = LogicalSide.SERVER
            }).use { scene ->
                val entity = scene.create("entity")
                entity.setSceneSource(SceneSource("test:outer.glb"))
                val hand = entity.resolveAddress(SceneAddress.self("hand"))!!
                val swordMount = hand.create("sword_mount").apply {
                    localTransform.apply {
                        translate(1f, 0f, 0f)
                        rotate(45f.deg, Vec3f.Y_AXIS)
                        scale(1.5f)
                    }
                    setSceneSource(SceneSource("test:sword.glb"))
                }
                swordMount.resolveAddress(SceneAddress.self("blade"))!!.attach(Collider(id = "blade"))

                val renderedOuter = renderModel(outerNode)
                val holder = renderedOuter.nodes.single().create("holder").apply {
                    localTransform.set(swordMount.localTransform)
                }
                val renderedBlade = renderModel(innerNode, root = holder.create("blade_mount"))
                val expected = renderedBlade.nodes.single().worldTransform.getTranslation()
                val actual = entity.placeSceneColliders(MutableMat4f(), Vec3.ZERO).single().volume.center

                assertEquals(expected.x.toDouble(), actual.x, 1e-5)
                assertEquals(expected.y.toDouble(), actual.y, 1e-5)
                assertEquals(expected.z.toDouble(), actual.z, 1e-5)
                renderedBlade.close()
                renderedOuter.close()
            }
        }
    }

    @Test
    fun `server scene stretch matches renderer pose including side branches`() {
        val foot = NodeDefinition(2, "foot", mutableListOf(), TrsTransformF().translate(0f, -1f, 0f))
        val knee = NodeDefinition(1, "knee", mutableListOf(foot), TrsTransformF().translate(0f, -1f, 0.01f))
        val tip = NodeDefinition(3, "tip", mutableListOf(), TrsTransformF().translate(0f, -0.5f, 0f))
        val hip = NodeDefinition(0, "hip", mutableListOf(knee, tip), TrsTransformF())
        foot.parent = knee
        knee.parent = hip
        tip.parent = hip
        val model = Model(0, listOf(ModelScene(listOf(hip))), emptySet())
        ModelPrefabImporter.setProvider(ModelAssetProvider { model }).use {
            Scene(SceneContext.SERVER).use { scene ->
                val entity = scene.create("entity")
                entity.setSceneSource(SceneSource("test:leg.glb"))
                val step = entity.create("step").apply { localTransform.translate(0f, -3f, 0f) }
                val footNode = entity.resolveAddress(SceneAddress.self("hip", "knee", "foot"))!!
                footNode.attach(IkChain(target = step.address, stretch = 2f))

                val armature = entity.componentLifecycle(ModelArmature.COMPONENT_ID) as ServerModelArmature
                val instance = armature.ensureMounted()!!
                ServerModelPoseDriver().update(
                    entity = null, root = entity, modelRoot = entity, instance = instance, baseAnimatorSpec = null
                )

                val drawn = renderModel(hip)
                val drawnStep = drawn.sceneRoot.create("step").apply { localTransform.translate(0f, -3f, 0f) }
                drawn.findNode("foot")!!.attach(
                    IkChain(target = drawnStep.address, stretch = 2f),
                    persistent = false,
                )
                applyRigConstraintsToPose(drawn.nodes.flatMap { it.walkPoseNodes() }, AnimatorEvaluationContext())

                val drawnByName = drawn.nodes.flatMap { it.walkPoseNodes() }.associateBy { it.poseName }
                instance.poseNodes.forEach { actualNode ->
                    val node = drawnByName.getValue(actualNode.poseName)
                    val actual = actualNode.localTransform
                    assertTrue(
                        Vec3f(node.localTransform.translation).distance(Vec3f(actual.translation)) < 1e-4f,
                        node.poseName
                    )
                    assertTrue(Vec3f(node.localTransform.scale).distance(Vec3f(actual.scale)) < 1e-4f, node.poseName)
                    assertEquals(1f, abs(node.localTransform.rotation.dot(actual.rotation)), 1e-4f, node.poseName)
                }
                drawn.close()
            }
        }
    }

    @Test
    fun `server collider follows ik target on scene nodes`() {
        val foot = NodeDefinition(2, "foot", mutableListOf(), TrsTransformF().translate(0f, -1f, 0f))
        val knee = NodeDefinition(1, "knee", mutableListOf(foot), TrsTransformF().translate(0f, -1f, 0.01f))
        val hip = NodeDefinition(0, "hip", mutableListOf(knee), TrsTransformF())
        foot.parent = knee
        knee.parent = hip
        val model = Model(0, listOf(ModelScene(listOf(hip))), emptySet())
        val goal = Vec3f(0.3f, -1.5f, 0.4f)

        ModelPrefabImporter.setProvider(ModelAssetProvider { model }).use {
            Scene(SceneContext.SERVER).use { scene ->
                val entity = scene.create("entity")
                entity.setSceneSource(SceneSource("test:ik_leg.glb"))
                val step = entity.create("step").apply { localTransform.translate(goal.x, goal.y, goal.z) }
                val footNode = entity.resolveAddress(SceneAddress.self("hip", "knee", "foot"))!!
                footNode.attach(Collider(id = "foot"))
                footNode.attach(IkChain(target = step.address))

                val armature = entity.componentLifecycle(ModelArmature.COMPONENT_ID) as ServerModelArmature
                val instance = armature.ensureMounted()!!
                ServerModelPoseDriver().update(
                    entity = null, root = entity, modelRoot = entity, instance = instance, baseAnimatorSpec = null
                )

                val center = entity.placeSceneColliders(MutableMat4f(), Vec3.ZERO).single().volume.center
                assertEquals(goal.x.toDouble(), center.x, 1e-3)
                assertEquals(goal.y.toDouble(), center.y, 1e-3)
                assertEquals(goal.z.toDouble(), center.z, 1e-3)
            }
        }
    }

    @Test
    fun `added nodes and nested model colliders follow scene pose and toggle with branch enabled`() {
        fun model(name: String, translation: Vec3f): Model {
            val node = NodeDefinition(
                0, name, mutableListOf(), TrsTransformF().translate(translation.x, translation.y, translation.z)
            )
            return Model(0, listOf(ModelScene(listOf(node))), emptySet())
        }

        val models = mapOf(
            "test:arm.glb" to model("arm", Vec3f(1f, 1f, 0f)),
            "test:sword.glb" to model("blade", Vec3f(0f, 0f, 1f)),
        )
        ModelPrefabImporter.setProvider(ModelAssetProvider { models[it.toString()] }).use {
            Scene(object : SceneContext {
                override val side = LogicalSide.SERVER
            }).use { scene ->
                val owner = scene.create("entity")
                owner.setSceneSource(SceneSource("test:arm.glb"))
                val arm = owner.resolveAddress(SceneAddress.self("arm"))!!
                val hand = arm.create("hand").apply {
                    localTransform.translate(1f, 0f, 0f)
                    attach(Collider(id = "hand"))
                }
                val sword = hand.create("sword").apply {
                    localTransform.translate(0f, 1f, 0f)
                    setSceneSource(SceneSource("test:sword.glb"))
                }
                sword.resolveAddress(SceneAddress.self("blade"))!!.attach(Collider(id = "blade"))

                val initial = owner.placeSceneColliders(MutableMat4f(), Vec3.ZERO).associateBy { it.name }
                assertEquals(Vec3(2.0, 1.0, 0.0), initial.getValue("hand").volume.center)
                assertEquals(Vec3(2.0, 2.0, 1.0), initial.getValue("blade").volume.center)

                hand.localTransform.translate(0f, 0f, 2f)
                val moved = owner.placeSceneColliders(MutableMat4f(), Vec3.ZERO).associateBy { it.name }
                assertEquals(Vec3(2.0, 1.0, 2.0), moved.getValue("hand").volume.center)
                assertEquals(Vec3(2.0, 2.0, 3.0), moved.getValue("blade").volume.center)

                hand.setEnabled(false)
                assertTrue(owner.placeSceneColliders(MutableMat4f(), Vec3.ZERO).isEmpty())
                hand.setEnabled(true)
                assertEquals(2, owner.placeSceneColliders(MutableMat4f(), Vec3.ZERO).size)
            }
        }
    }

    @Test
    fun `recursive and deep nested scene model colliders handle cycles and arbitrary depth`() {
        val leaf = NodeDefinition(0, "hand", mutableListOf(), TrsTransformF().translate(1f, 0f, 0f))
        val model = Model(0, listOf(ModelScene(listOf(leaf))), emptySet())
        ModelPrefabImporter.setProvider(ModelAssetProvider { model }).use {
            Scene(SceneContext.SERVER).use { scene ->
                val root = scene.create("entity")
                root.setSceneSource(SceneSource("test:level_0.glb"))
                assertTrue(root.hasSourceCycle(SceneSource("test:level_0.glb")))

                var cursor = root
                for (level in 1..10) {
                    val hand = cursor.resolveAddress(SceneAddress.self("hand"))!!
                    val child = hand.create("level_$level")
                    child.setSceneSource(SceneSource("test:level_$level.glb"))
                    cursor = child
                }
                cursor.resolveAddress(SceneAddress.self("hand"))!!.attach(Collider(id = "deep_tip"))

                val placed = root.placeSceneColliders(MutableMat4f(), Vec3.ZERO)
                assertEquals(1, placed.size)
                assertEquals(11.0, placed.single().volume.center.x, 1e-4)
            }
        }
    }

    @Test
    fun `animation sceneOps spawn and roll back non-persistent colliders via ServerModelPoseDriver`() {
        val hand = NodeDefinition(0, "hand", mutableListOf(), TrsTransformF().translate(1f, 0f, 0f))
        val model = Model(0, listOf(ModelScene(listOf(hand))), emptySet())
        ModelPrefabImporter.setProvider(ModelAssetProvider { model }).use {
            Scene(SceneContext.SERVER).use { scene ->
                val root = scene.create("boss")
                root.setSceneSource(SceneSource("test:boss.glb"))

                val strikeTag =
                    SceneComponentData.encode(Collider(id = "sword_arc", offset = Vec3f(2f, 0f, 0f)), enabled = true)!!
                val animId = "test:strike"
                val asset = AnimationAsset(
                    duration = 2f,
                    sceneOps = listOf(
                        AnimationSceneOp(
                            op = PrefabOp.SetComponent(
                                path = listOf(ScenePathSegment("hand")),
                                id = UUID.randomUUID(),
                                component = strikeTag,
                            ),
                            windows = listOf(AnimationWindow(0.5f, 1.5f)),
                        ),
                    ),
                )
                AnimationAssets.put(animId, asset)
                root.attach(
                    AnimatorComponent(
                        layers = listOf(
                            ClipAnimationLayerSpec(
                                id = "atk",
                                animation = animId,
                                playMode = AnimationPlayMode.Once,
                                startGameTime = 0L,
                            )
                        )
                    )
                )
                val saveBefore = SceneTreeData.write(root, syncOnly = false)
                val revisionBefore = scene.revision

                val armature = root.componentLifecycle(ModelArmature.COMPONENT_ID) as ServerModelArmature
                val instance = armature.ensureMounted()!!
                val driver = ServerModelPoseDriver()

                driver.update(
                    entity = null,
                    root = root,
                    modelRoot = root,
                    instance = instance,
                    baseAnimatorSpec = null,
                    gameTime = 20L,
                    partialTick = 0f
                )
                val active = root.placeSceneColliders(MutableMat4f(), Vec3.ZERO)
                assertEquals(listOf("sword_arc"), active.map { it.name })
                assertEquals(Vec3(3.0, 0.0, 0.0), active.single().volume.center)
                assertEquals(saveBefore, SceneTreeData.write(root, syncOnly = false))
                assertTrue(scene.revision >= revisionBefore)

                driver.reset()
                assertFalse(root.placeSceneColliders(MutableMat4f(), Vec3.ZERO).any { it.name == "sword_arc" })
            }
        }
    }

    @Test
    fun `scene colliders place across multiple models and standalone scene objects`() {
        val armDef = NodeDefinition(0, "arm", mutableListOf(), TrsTransformF().translate(1f, 0f, 0f))
        val hatDef = NodeDefinition(0, "hat", mutableListOf(), TrsTransformF().translate(0f, 2f, 0f))
        val armAsset = Model(0, listOf(ModelScene(listOf(armDef))), emptySet())
        val hatAsset = Model(0, listOf(ModelScene(listOf(hatDef))), emptySet())

        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("actor")
            val mountOne = root.create("arm_mount")
            val mountTwo = root.create("hat_mount")
            mountOne.localTransform.translate(0f, 0f, 3f)
            val first = mountModelFlow(MutableStateFlow(armAsset), root = mountOne).apply {
                findNode("arm")!!.attach(Collider(id = "arm_col"))
            }
            val second = mountModelFlow(MutableStateFlow(hatAsset), root = mountTwo).apply {
                findNode("hat")!!.attach(Collider(id = "hat_col"))
            }
            val shield = root.create("shield").apply {
                localTransform.translate(-2f, 1f, 0f)
                attach(Collider(id = "shield_col"))
            }

            val placed = root.placeSceneColliders(MutableMat4f(), Vec3.ZERO).associateBy { it.name }
            assertEquals(setOf("arm_col", "hat_col", "shield_col"), placed.keys)
            assertEquals(Vec3(1.0, 0.0, 3.0), placed.getValue("arm_col").volume.center)
            assertEquals(Vec3(0.0, 2.0, 0.0), placed.getValue("hat_col").volume.center)
            assertEquals(Vec3(-2.0, 1.0, 0.0), placed.getValue("shield_col").volume.center)

            shield.setEnabled(false)
            assertEquals(
                setOf("arm_col", "hat_col"), root.placeSceneColliders(MutableMat4f(), Vec3.ZERO).map { it.name }.toSet()
            )

            shield.setEnabled(true)
            assertEquals(
                setOf("arm_col", "hat_col", "shield_col"), root.collectSceneColliderSpecs().map { it.second.id }.toSet()
            )

            first.close()
            second.close()
        }
    }
}
