package ru.hollowhorizon.hollowengine.client.scene

import kotlinx.coroutines.flow.MutableStateFlow
import ru.hollowhorizon.hollowengine.client.models.bedrock.BedrockContext
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationData
import ru.hollowhorizon.hollowengine.client.models.internal.animations.interpolations.Interpolator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimationPose
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PosePriorities
import ru.hollowhorizon.hollowengine.client.models.internal.animator.poseContributor
import ru.hollowhorizon.hollowengine.client.models.internal.manager.AnimatorAssets
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.Model
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneSource
import ru.hollowhorizon.hollowengine.common.scene.calculateBounds
import ru.hollowhorizon.hollowengine.common.scene.sceneModels
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.rl
import kotlin.test.*
import ru.hollowhorizon.hollowengine.client.models.internal.Model as AssetModel
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelScene

class SceneModelsTest {
    private val modelDescriptor = ComponentDescriptor("test:scene_models_model".rl, Model::class, Model.serializer())
    private val meshDescriptor = ComponentDescriptor("test:scene_models_mesh".rl, Mesh::class, Mesh.serializer())
    private var registeredModel = false
    private var registeredMesh = false

    @BeforeTest
    fun setUp() {
        if (ComponentDescriptorRegistry.descriptorOrNull(Model::class) == null) {
            ComponentDescriptorRegistry.register(modelDescriptor)
            registeredModel = true
        }
        if (ComponentDescriptorRegistry.descriptorOrNull(Mesh::class) == null) {
            ComponentDescriptorRegistry.register(meshDescriptor)
            registeredMesh = true
        }
    }

    @AfterTest
    fun tearDown() {
        if (registeredModel) ComponentDescriptorRegistry.unregisterDescriptor(modelDescriptor.id)
        if (registeredMesh) ComponentDescriptorRegistry.unregisterDescriptor(meshDescriptor.id)
    }

    @Test
    fun `Model component mounts, updates rig in place, remounts on asset change, suspends, and cleans up on detach`() {
        val context = ClientSceneContext()
        Scene(context).use { scene ->
            val node = scene.create("prop")
            val id = node.attach(Model(model = ""))

            val first = assertNotNull(node.modelMountOf(id))
            val mount = first.sceneRoot
            assertSame(node, mount.physicalParent)
            val child = mount.create("marker")

            val updatedRig = ModelRig(bones = mapOf("root" to RigBone(pose = RigPose(position = Vec3f(0f, 1f, 0f)))))
            node.setComponent(id, Model(model = "", rig = updatedRig))
            val afterRig = assertNotNull(node.modelMountOf(id))
            assertSame(first, afterRig)
            assertEquals(updatedRig, afterRig.rig)
            assertSame(child, mount.children.single())

            node.setEnabled(false)
            assertFalse(mount.isActive)
            assertFalse(mount.isRemoved)

            node.setEnabled(true)
            assertSame(first, node.modelMountOf(id))

            // Changing the model asset path unmounts the previous branch and mounts a fresh one.
            node.setComponent(id, Model(model = " "))
            assertTrue(mount.isRemoved)
            val remounted = assertNotNull(node.modelMountOf(id))
            val remountedRoot = remounted.sceneRoot
            assertNotSame(mount, remountedRoot)

            node.detach(id)
            assertNull(node.modelMountOf(id))
            assertTrue(remountedRoot.isRemoved)
        }
    }

    @Test
    fun `Model component skips recursive model mounts without throwing`() {
        val context = ClientSceneContext()
        Scene(context).use { scene ->
            val root = scene.create("root")
            root.setMountSource(SceneSource("test:models/loop.gltf"))
            val id = root.attach(Model(model = "test:models/loop.gltf"))
            assertNull(root.modelMountOf(id))
        }
    }

    @Test
    fun `scene calculateBounds computes transformed bounds for active meshes only`() {
        val context = ClientSceneContext()
        Scene(context).use { scene ->
            val box = scene.create("box")
            box.localTransform.translate(2f, 1f, 0f).scale(2f)
            val id = box.attach(Mesh(BuiltInMeshIds.CUBE))
            val bounds = assertNotNull(box.calculateBounds())
            assertEquals(Vec3f(1f, 0f, -1f), bounds.min)
            assertEquals(Vec3f(3f, 2f, 1f), bounds.max)

            box.setEnabled(false)
            assertNull(box.calculateBounds())

            box.setEnabled(true)
            box.detach(id)
            assertNull(box.calculateBounds())
        }
    }

    @Test
    fun `ClientModelMount applies static rig pose on rig update without ModelPoseDriver`() {
        val arm = NodeDefinition(0, "arm", mutableListOf(), TrsTransformF().translate(0f, 1f, 0f))
        val asset = AssetModel(0, listOf(ModelScene(listOf(arm))), emptySet())

        mountModelFlow(MutableStateFlow(asset)).use { mount ->
            mount.rig = ModelRig(
                bones = mapOf("arm" to RigBone(pose = RigPose(position = Vec3f(1f, 2f, 3f)))),
            )
            val posed = assertNotNull(mount.findNode("arm"))
            assertEquals(Vec3f(1f, 3f, 3f), Vec3f(posed.localTransform.translation))

            mount.rig = ModelRig.EMPTY
            assertEquals(Vec3f(0f, 1f, 0f), Vec3f(posed.localTransform.translation))
        }
    }

    @Test
    fun `ClientModelAnimator drives one targeted model anywhere in hierarchy and resets cleanly when retargeted`() {
        val animDesc = ComponentDescriptor(
            "test:scene_models_animator".rl,
            AnimatorComponent::class,
            AnimatorComponent.serializer()
        )
        val regAnim = ComponentDescriptorRegistry.descriptorOrNull(AnimatorComponent::class) == null
        if (regAnim) ComponentDescriptorRegistry.register(animDesc)
        val animatorAssetId = "test:scene_models_multi_anim".rl
        AnimatorAssets.register(
            animatorAssetId,
            Animator(
                layers = listOf(
                    ClipAnimationLayerSpec(id = "lift", animation = "lift", playMode = AnimationPlayMode.Loop),
                ),
            ),
        )
        try {
            val translation = object : Interpolator<Vec3f> {
                override val duration: Float = 1f
                override fun compute(time: Float, context: BedrockContext): Vec3f = Vec3f(0f, 2f, 0f)
            }
            val clip = AnimationClip(
                name = "lift",
                nodes = mapOf(
                    0 to AnimationData(
                        translation = translation,
                        rotation = null,
                        scale = null,
                        weights = null
                    )
                ),
            )
            val assetA = AssetModel(
                0,
                listOf(ModelScene(listOf(NodeDefinition(0, "bone_a", mutableListOf(), TrsTransformF())))),
                emptySet(),
                animations = listOf(clip)
            )
            val assetB = AssetModel(
                0,
                listOf(ModelScene(listOf(NodeDefinition(0, "bone_b", mutableListOf(), TrsTransformF())))),
                emptySet(),
                animations = listOf(clip)
            )

            Scene(ClientSceneContext()).use { scene ->
                val ownNode = scene.create("own_node")
                ownNode.attach(Model(model = ""))
                val ownAnimatorId = ownNode.attach(AnimatorComponent(animator = animatorAssetId.toString()))
                val ownMount = assertNotNull(ownNode.firstActiveModelMount())
                val ownRuntime = assertNotNull(ownNode.modelAnimatorComponent())

                assertSame(ownRuntime, SceneAnimators.animatorFor(ownMount))
                ownRuntime.advance(AnimatorEvaluationContext().apply { gameTime = 0.25f }, frame = 1L)
                assertEquals(1L, ownRuntime.driver.posedFrame)

                val rootA = scene.create("node_a")
                val rootB = scene.create("node_b")
                val sibling = scene.create("controller")
                mountModelFlow(MutableStateFlow(assetA), root = rootA).use { flowA ->
                    mountModelFlow(MutableStateFlow(assetB), root = rootB).use { flowB ->
                        val animId = sibling.attach(
                            AnimatorComponent(animator = animatorAssetId.toString(), target = rootA.address),
                        )
                        val animRuntime = assertNotNull(sibling.modelAnimatorComponent())

                        assertSame(animRuntime, SceneAnimators.animatorFor(flowA))
                        assertNull(SceneAnimators.animatorFor(flowB))

                        val context = AnimatorEvaluationContext().apply { gameTime = 0.5f }
                        animRuntime.advance(context, frame = 2L)
                        assertEquals(2L, animRuntime.driver.posedFrame)
                        assertEquals(2f, flowA.findNode("bone_a")!!.localTransform.translation.y, 0.05f)

                        // Retargeting switches the bound mount, unbinds the previous one, and resets the driver.
                        sibling.setComponent(
                            animId,
                            AnimatorComponent(animator = animatorAssetId.toString(), target = rootB.address),
                        )
                        assertNull(SceneAnimators.animatorFor(flowA))
                        assertSame(animRuntime, SceneAnimators.animatorFor(flowB))
                        assertEquals(Long.MIN_VALUE, animRuntime.driver.posedFrame)

                        animRuntime.advance(context, frame = 3L)
                        assertEquals(3L, animRuntime.driver.posedFrame)
                        assertEquals(2f, flowB.findNode("bone_b")!!.localTransform.translation.y, 0.05f)
                    }
                }
                ownNode.detach(ownAnimatorId)
                assertNull(SceneAnimators.animatorFor(ownMount))
            }
        } finally {
            AnimatorAssets.unregister(animatorAssetId)
            if (regAnim) ComponentDescriptorRegistry.unregisterDescriptor(animDesc.id)
        }
    }

    @Test
    fun `AnimatorComponent layers and MontageComponent compose cleanly on any targeted model`() {
        val animDesc = ComponentDescriptor(
            "test:scene_models_animator_layers".rl,
            AnimatorComponent::class,
            AnimatorComponent.serializer()
        )
        val montageDesc =
            ComponentDescriptor("test:scene_models_montage".rl, MontageComponent::class, MontageComponent.serializer())
        val regAnim = ComponentDescriptorRegistry.descriptorOrNull(AnimatorComponent::class) == null
        val regMontage = ComponentDescriptorRegistry.descriptorOrNull(MontageComponent::class) == null
        if (regAnim) ComponentDescriptorRegistry.register(animDesc)
        if (regMontage) ComponentDescriptorRegistry.register(montageDesc)
        try {
            val translation = object : Interpolator<Vec3f> {
                override val duration: Float = 1f
                override fun compute(time: Float, context: BedrockContext): Vec3f = Vec3f(0f, 3f, 0f)
            }
            val clip = AnimationClip(
                name = "jump",
                nodes = mapOf(
                    0 to AnimationData(
                        translation = translation,
                        rotation = null,
                        scale = null,
                        weights = null
                    )
                ),
            )
            val asset = AssetModel(
                0,
                listOf(ModelScene(listOf(NodeDefinition(0, "bone", mutableListOf(), TrsTransformF())))),
                emptySet(),
                animations = listOf(clip)
            )

            Scene(ClientSceneContext()).use { scene ->
                val modelNode = scene.create("model_node")
                val controllerNode = scene.create("controller_node")
                val montageNode = scene.create("montage_node")
                mountModelFlow(MutableStateFlow(asset), root = modelNode).use { mount ->
                    val clipLayer =
                        ClipAnimationLayerSpec(id = "npc:jump", animation = "jump", playMode = AnimationPlayMode.Loop)
                    controllerNode.attach(AnimatorComponent(target = modelNode.address, layers = listOf(clipLayer)))
                    val animRuntime = assertNotNull(controllerNode.modelAnimatorComponent())

                    val montageLayer = MontageLayerSpec(id = "montage:test", montage = "test:montages/none")
                    val montageId = montageNode.attach(
                        MontageComponent(
                            montages = listOf(montageLayer),
                            target = modelNode.address
                        )
                    )
                    assertEquals(listOf(montageLayer), SceneMontages.layersFor(mount))

                    animRuntime.advance(AnimatorEvaluationContext().apply { gameTime = 0.5f }, frame = 1L)
                    assertEquals(3f, mount.findNode("bone")!!.localTransform.translation.y, 0.05f)

                    montageNode.detach(montageId)
                    assertTrue(SceneMontages.layersFor(mount).isEmpty())
                }
            }
        } finally {
            if (regMontage) ComponentDescriptorRegistry.unregisterDescriptor(montageDesc.id)
            if (regAnim) ComponentDescriptorRegistry.unregisterDescriptor(animDesc.id)
        }
    }

    @Test
    fun `SceneSource model imports ModelArmature on ClientSceneContext and cleans up on clear or detach`() {
        val modelLoc = "test:models/direct.glb"
        val asset = AssetModel(
            0,
            listOf(ModelScene(listOf(NodeDefinition(0, "spine", mutableListOf(), TrsTransformF())))),
            emptySet(),
        )
        val flow = MutableStateFlow(asset)
        testModelFlowResolver = { if (it == modelLoc) flow else null }
        ModelPrefabImporter.invalidate()
        try {
            Scene(ClientSceneContext()).use { scene ->
                val root = scene.create("actor")
                root.setSceneSource(SceneSource(modelLoc))
                val mount = assertNotNull(ClientModelMount.ofRoot(root))
                assertTrue(mount.isMounted)
                assertEquals(listOf(mount), root.activeModelMounts())
                assertEquals(1, root.sceneModels().size)
                assertEquals(modelLoc, root.sceneModels().single().model)
                assertSame(mount, root.sceneModels().single().resolveClientMount())
                assertNotNull(root.importedChild(ru.hollowhorizon.hollowengine.common.scene.ScenePathSegment("spine")))

                root.setSceneSource(null)
                assertNull(ClientModelMount.ofRoot(root))
                assertFalse(mount.isMounted)
                assertTrue(root.sceneModels().isEmpty())

                root.setSceneSource(SceneSource(modelLoc))
                val second = assertNotNull(ClientModelMount.ofRoot(root))
                assertTrue(second.isMounted)
                root.unpackSceneSource()
                assertNull(root.sceneSource)
                assertTrue(root.hasModelArmature())
                assertNotNull(root.children.single { it.name == "spine" }.createdId)
                assertSame(second, ClientModelMount.ofRoot(root))

                root.detach(ModelArmature.COMPONENT_ID)
                assertNull(ClientModelMount.ofRoot(root))
                assertFalse(second.isMounted)
            }
        } finally {
            testModelFlowResolver = null
            ModelPrefabImporter.invalidate()
        }
    }

    @Test
    fun `PosePipeline executes contributors in priority order and wakes settled drivers`() {
        val translation = object : Interpolator<Vec3f> {
            override val duration: Float = 1f
            override fun compute(time: Float, context: BedrockContext): Vec3f = Vec3f(1f, 0f, 0f)
        }
        val clip = AnimationClip(
            name = "step",
            nodes = mapOf(0 to AnimationData(translation = translation, rotation = null, scale = null, weights = null)),
        )
        val asset = AssetModel(
            0,
            listOf(ModelScene(listOf(NodeDefinition(0, "bone", mutableListOf(), TrsTransformF())))),
            emptySet(),
            animations = listOf(clip),
        )
        val animDesc = ComponentDescriptor(
            "test:pipeline_animator".rl,
            AnimatorComponent::class,
            AnimatorComponent.serializer(),
        )
        val regAnim = ComponentDescriptorRegistry.descriptorOrNull(AnimatorComponent::class) == null
        if (regAnim) ComponentDescriptorRegistry.register(animDesc)
        try {
            Scene(ClientSceneContext()).use { scene ->
                val node = scene.create("actor")
                mountModelFlow(MutableStateFlow(asset), root = node).use { mount ->
                    // Initially empty pipeline settles at rest.
                    mount.poseDriver.update(mount, AnimatorEvaluationContext().apply { gameTime = 0f }, frame = 1L)
                    assertEquals(0f, mount.findNode("bone")!!.localTransform.translation.x, 0.01f)

                    // Registering a procedural contributor wakes the settled driver and preserves ascending priority order.
                    val calls = mutableListOf<Int>()
                    mount.posePipeline.register(
                        "custom_post",
                        poseContributor(PosePriorities.PROCEDURAL + 50) { target, _ ->
                            calls += 2
                            val pose = AnimationPose().apply { bone(0).translation = Vec3f(4f, 0f, 0f) }
                            target.apply(pose, LayerBlendMode.Override, 1f)
                        },
                    )
                    mount.posePipeline.register(
                        "custom_pre",
                        poseContributor(PosePriorities.PROCEDURAL) { target, _ ->
                            calls += 1
                            val pose = AnimationPose().apply { bone(0).translation = Vec3f(2f, 0f, 0f) }
                            target.apply(pose, LayerBlendMode.Override, 1f)
                        },
                    )
                    node.attach(
                        AnimatorComponent(
                            layers = listOf(ClipAnimationLayerSpec(id = "walk", animation = "step", playMode = AnimationPlayMode.Loop))
                        )
                    )

                    mount.poseDriver.update(mount, AnimatorEvaluationContext().apply { gameTime = 0.5f }, frame = 2L)
                    assertEquals(listOf(1, 2), calls)
                    assertEquals(4f, mount.findNode("bone")!!.localTransform.translation.x, 0.01f)

                    mount.posePipeline.unregister("custom_post")
                    mount.poseDriver.update(mount, AnimatorEvaluationContext().apply { gameTime = 1.0f }, frame = 3L)
                    assertEquals(listOf(1, 2, 1), calls)
                    assertEquals(2f, mount.findNode("bone")!!.localTransform.translation.x, 0.01f)
                }
            }
        } finally {
            if (regAnim) ComponentDescriptorRegistry.unregisterDescriptor(animDesc.id)
        }
    }
}
