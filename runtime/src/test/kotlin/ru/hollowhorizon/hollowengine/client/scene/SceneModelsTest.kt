package ru.hollowhorizon.hollowengine.client.scene

import kotlinx.coroutines.flow.MutableStateFlow
import net.minecraft.resources.ResourceLocation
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
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.models.internal.manager.PreparedModelUpdate
import ru.hollowhorizon.hollowengine.client.ui.HollowUiSurface
import ru.hollowhorizon.hollowengine.client.ui.PipelinedUiFrameBuilder
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.colliders.Collider
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.*
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.test.*
import ru.hollowhorizon.hollowengine.client.models.internal.Model as AssetModel
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelScene

class SceneModelsTest {
    private val meshTypeId = "test:scene_models_mesh".rl
    private var registeredMesh = false
    private var registeredArmature = false

    @BeforeTest
    fun setUp() {
        if (ComponentRegistry.ofOrNull(Mesh::class) == null) {
            ComponentRegistry.register(meshTypeId, Mesh::class)
            registeredMesh = true
        }
        if (ComponentRegistry.ofOrNull(ModelArmature::class) == null) {
            ComponentRegistry.register(ModelArmature.TYPE_ID, ModelArmature::class)
            registeredArmature = true
        }
    }

    @AfterTest
    fun tearDown() {
        testModelFlowResolver = null
        ModelPrefabImporter.invalidate()
        if (registeredArmature) ComponentRegistry.unregister(ModelArmature.TYPE_ID)
        if (registeredMesh) ComponentRegistry.unregister(meshTypeId)
    }

    @Test
    fun `SceneSource mounts via ModelArmature, toggles activity, swaps source, and cleans up on clear`() {
        val assetA = AssetModel(
            0,
            listOf(ModelScene(listOf(NodeDefinition(0, "arm", mutableListOf(), TrsTransformF())))),
            emptySet(),
        )
        val assetB = AssetModel(
            0,
            listOf(ModelScene(listOf(NodeDefinition(0, "leg", mutableListOf(), TrsTransformF())))),
            emptySet(),
        )
        val flows = mapOf(
            "test:models/prop_a.gltf" to MutableStateFlow(assetA),
            "test:models/prop_b.gltf" to MutableStateFlow(assetB),
        )
        testModelFlowResolver = flows::get
        ModelPrefabImporter.invalidate()

        val context = ClientSceneContext()
        Scene(context).use { scene ->
            val node = scene.create("prop")
            node.setSceneSource(SceneSource("test:models/prop_a.gltf"))

            val first = assertNotNull(ClientModelMount.ofRoot(node))
            assertTrue(node.hasModelArmature())
            assertNotNull(first.findNode("arm"))
            val child = node.create("marker")

            node.enabled = false
            assertFalse(node.isActive)
            assertFalse(node.isRemoved)
            assertTrue(child in node.children)

            node.enabled = true
            assertSame(first, ClientModelMount.ofRoot(node))

            node.setSceneSource(SceneSource("test:models/prop_b.gltf"))
            val remounted = assertNotNull(ClientModelMount.ofRoot(node))
            assertTrue(remounted.isMounted)
            assertNull(node.child("arm"))
            assertNotNull(remounted.findNode("leg"))
            assertTrue(child in node.children)

            node.setSceneSource(null)
            assertNull(ClientModelMount.ofRoot(node))
            assertFalse(remounted.isMounted)
            assertFalse(node.hasModelArmature())
        }
    }

    @Test
    fun `SceneSource detects recursive model cycles and ModelArmature skips cyclic mounts`() {
        val context = ClientSceneContext()
        Scene(context).use { scene ->
            val root = scene.create("root")
            root.setSceneSource(SceneSource("test:models/loop.gltf"))
            val child = root.create("child")
            assertTrue(child.hasSourceCycle(SceneSource("test:models/loop.gltf")))
            assertFalse(child.hasSourceCycle(SceneSource("test:models/other.gltf")))
            assertFalse(child.hasSourceCycle(SceneSource("")))
            child.attach(ModelArmature("test:models/loop.gltf"))
            assertNull(ClientModelMount.ofRoot(child))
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

            box.enabled = false
            assertNull(box.calculateBounds())

            box.enabled = true
            box.detach(id)
            assertNull(box.calculateBounds())
        }
    }

    @Test
    fun `SceneAnimator drives one targeted model anywhere in hierarchy and resets cleanly when retargeted`() {
        val animId = "test:scene_models_animator".rl
        val regAnim = ComponentRegistry.ofOrNull(AnimatorComponent::class) == null
        if (regAnim) ComponentRegistry.register(animId, AnimatorComponent::class)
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
                        translation = translation, rotation = null, scale = null, weights = null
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
                mountModelFlow(MutableStateFlow(assetA), root = ownNode).use { ownMount ->
                    val ownAnimatorId = ownNode.attach(AnimatorComponent(animator = animatorAssetId.toString()))
                    val ownRuntime = assertNotNull(ownNode.sceneAnimatorComponent())

                    assertSame(ownRuntime, ownMount.activeAnimator())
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
                            val animRuntime = assertNotNull(sibling.sceneAnimatorComponent())

                            assertSame(animRuntime, flowA.activeAnimator())
                            assertNull(flowB.activeAnimator())

                            val context = AnimatorEvaluationContext().apply { gameTime = 0.5f }
                            animRuntime.advance(context, frame = 2L)
                            assertEquals(2L, animRuntime.driver.posedFrame)
                            assertEquals(2f, flowA.findNode("bone_a")!!.localTransform.translation.y, 0.05f)

                            // Retargeting switches the bound target, unbinds the previous one, and resets the driver.
                            sibling.setComponent(
                                animId,
                                AnimatorComponent(animator = animatorAssetId.toString(), target = rootB.address),
                            )
                            assertNull(flowA.activeAnimator())
                            assertSame(animRuntime, flowB.activeAnimator())
                            assertEquals(Long.MIN_VALUE, animRuntime.driver.posedFrame)

                            animRuntime.advance(context, frame = 3L)
                            assertEquals(3L, animRuntime.driver.posedFrame)
                            assertEquals(2f, flowB.findNode("bone_b")!!.localTransform.translation.y, 0.05f)
                        }
                    }
                    ownNode.detach(ownAnimatorId)
                    assertNull(ownMount.activeAnimator())

                    // Deferred target mounting: AnimatorComponent attached before mount binds automatically once mounted.
                    val deferredTarget = scene.create("deferred_target")
                    val deferredCtrl = scene.create("deferred_ctrl")
                    deferredCtrl.attach(
                        AnimatorComponent(animator = animatorAssetId.toString(), target = deferredTarget.address),
                    )
                    val deferredRuntime = assertNotNull(deferredCtrl.sceneAnimatorComponent())
                    mountModelFlow(MutableStateFlow(assetA), root = deferredTarget).use { deferredMount ->
                        assertSame(deferredRuntime, deferredMount.activeAnimator())
                    }
                    assertEquals(Long.MIN_VALUE, deferredRuntime.driver.posedFrame)
                }
            }
        } finally {
            AnimatorAssets.unregister(animatorAssetId)
            if (regAnim) ComponentRegistry.unregister(animId)
        }
    }

    @Test
    fun `AnimatorComponent composes baked clips and anim assets on models and plain SceneObject hierarchies`() {
        val animId = "test:scene_models_animator_layers".rl
        val colliderId = "test:scene_models_collider".rl
        val regAnim = ComponentRegistry.ofOrNull(AnimatorComponent::class) == null
        val regCollider = ComponentRegistry.ofOrNull(Collider::class) == null
        if (regAnim) ComponentRegistry.register(animId, AnimatorComponent::class)
        if (regCollider) ComponentRegistry.register(colliderId, Collider::class)
        try {
            val translation = object : Interpolator<Vec3f> {
                override val duration: Float = 1f
                override fun compute(time: Float, context: BedrockContext): Vec3f = Vec3f(0f, 3f, 0f)
            }
            val clip = AnimationClip(
                name = "jump",
                nodes = mapOf(
                    0 to AnimationData(
                        translation = translation, rotation = null, scale = null, weights = null
                    )
                ),
            )
            val asset = AssetModel(
                0,
                listOf(ModelScene(listOf(NodeDefinition(0, "bone", mutableListOf(), TrsTransformF())))),
                emptySet(),
                animations = listOf(clip)
            )
            val fxAnimId = "test:animations/fx_overlay"
            val spawnedColliderId = UUID.randomUUID()
            val colliderTag = checkNotNull(SceneComponentData.encode(Collider(id = "hit"), enabled = true))
            AnimationAssets.put(
                fxAnimId,
                AnimationAsset(
                    duration = 2f,
                    attachments = listOf(
                        AnimationAttachment(SceneAddress.self("bone"), spawnedColliderId, colliderTag),
                    ),
                ),
            )

            Scene(ClientSceneContext()).use { scene ->
                val modelNode = scene.create("model_node")
                val controllerNode = scene.create("controller_node")
                mountModelFlow(MutableStateFlow(asset), root = modelNode).use { mount ->
                    val clipLayer =
                        ClipAnimationLayerSpec(id = "npc:jump", animation = "jump", playMode = AnimationPlayMode.Loop)
                    val animLayer = ClipAnimationLayerSpec(
                        id = "fx:overlay", animation = fxAnimId, playMode = AnimationPlayMode.Loop
                    )
                    controllerNode.attach(
                        AnimatorComponent(target = modelNode.address, layers = listOf(clipLayer, animLayer))
                    )
                    val animRuntime = assertNotNull(controllerNode.sceneAnimatorComponent())

                    animRuntime.advance(AnimatorEvaluationContext().apply { gameTime = 0.5f }, frame = 1L)
                    assertEquals(3f, mount.findNode("bone")!!.localTransform.translation.y, 0.05f)
                    assertNotNull(mount.findNode("bone")!!.component(spawnedColliderId))
                }

                val plainRoot = scene.create("door_prefab")
                val panel = plainRoot.create("panel").apply {
                    localTransform.set(TrsTransformF().translate(1f, 0f, 0f))
                }
                val panelColliderId = panel.attach(Collider(id = "door_box", offset = Vec3f(0f, 0f, 0f)))
                val plainAnimId = "test:animations/door_open"
                AnimationAssets.put(
                    plainAnimId,
                    AnimationAsset(
                        duration = 2f,
                        nodes = listOf(
                            NodeAnimationTrack(
                                node = "panel",
                                property = NodeTrackProperty.POSITION,
                                curves = listOf(
                                    TrackCurve(0, keys = listOf(CurveKey(0f, 4f, CurveInterpolation.LINEAR))),
                                ),
                            ),
                            NodeAnimationTrack(
                                node = "panel",
                                property = NodeTrackProperty.ENABLED,
                                curves = listOf(
                                    TrackCurve(0, keys = listOf(CurveKey(0f, 0f, CurveInterpolation.LINEAR))),
                                ),
                            ),
                        ),
                        properties = listOf(
                            PropertyAnimationTrack(
                                target = SceneAddress.self("panel"),
                                componentId = panelColliderId,
                                property = "offset",
                                curves = listOf(
                                    TrackCurve(1, keys = listOf(CurveKey(0f, 2.5f, CurveInterpolation.LINEAR))),
                                ),
                            ),
                        ),
                    ),
                )
                plainRoot.attach(
                    AnimatorComponent(
                        layers = listOf(
                            ClipAnimationLayerSpec(
                                id = "open", animation = plainAnimId, playMode = AnimationPlayMode.Loop
                            )
                        )
                    )
                )
                val plainRuntime = assertNotNull(plainRoot.sceneAnimatorComponent())
                plainRuntime.advance(AnimatorEvaluationContext().apply { gameTime = 0.5f }, frame = 10L)
                assertEquals(5f, panel.localTransform.translation.x, 1e-4f)
                assertFalse(panel.enabled)
                assertEquals(2.5f, (panel.component(panelColliderId) as Collider).offset.y, 1e-4f)

                plainRuntime.advance(AnimatorEvaluationContext().apply { gameTime = 1.0f }, frame = 11L)
                assertEquals(5f, panel.localTransform.translation.x, 1e-4f)
            }
        } finally {
            if (regCollider) ComponentRegistry.unregister(colliderId)
            if (regAnim) ComponentRegistry.unregister(animId)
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
                assertNotNull(root.child("spine"))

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
                assertFalse(root.children.single { it.name == "spine" }.isImported)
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
        val animId = "test:pipeline_animator".rl
        val regAnim = ComponentRegistry.ofOrNull(AnimatorComponent::class) == null
        if (regAnim) ComponentRegistry.register(animId, AnimatorComponent::class)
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
                            layers = listOf(
                                ClipAnimationLayerSpec(
                                    id = "walk", animation = "step", playMode = AnimationPlayMode.Loop
                                )
                            )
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
            if (regAnim) ComponentRegistry.unregister(animId)
        }
    }

    @Test
    fun `model publication waits for preview assembly before reloading the model and its dependent prefab`() {
        val ns = "test_notify_pub"
        val modelLoc = "$ns:models/actor.gltf".rl
        val variantId = "$ns:variants/actor".rl
        val stored = mapOf(
            variantId to ScenePrefab.of(
                base = modelLoc.toString(),
                ops = listOf(PrefabOp.AddNode(name = "Badge")),
            ),
        )
        val source = object : PrefabSource {
            override val namespace = ns
            override fun list() = stored.keys.toList()
            override fun read(id: ResourceLocation) = stored[id]
        }
        val flow = MutableStateFlow(AssetModel.EMPTY)
        testModelFlowResolver = { loc -> if (loc == modelLoc.toString()) flow else null }
        ScenePrefabs.register(source)
        ModelPrefabImporter.invalidate()
        try {
            Scene(ClientSceneContext()).use { scene ->
                val direct = scene.create("direct").apply {
                    setSceneSource(SceneSource(modelLoc.toString()))
                }
                val variant = scene.create("variant").apply {
                    setSceneSource(SceneSource(variantId.toString()))
                }
                assertFalse(direct.sourceReady)
                assertFalse(variant.sourceReady)
                assertNull(direct.child("head"))
                assertNull(variant.child("head"))

                val model = AssetModel(
                    0,
                    listOf(ModelScene(listOf(NodeDefinition(0, "head", mutableListOf(), TrsTransformF())))),
                    emptySet(),
                )
                val update = PreparedModelUpdate(exists = true, loaded = Result.success(model))
                val building = CountDownLatch(1)
                val release = CountDownLatch(1)
                val publishing = CountDownLatch(1)
                val render = CompletableFuture.runAsync {
                    val pipeline = PipelinedUiFrameBuilder()
                    pipeline.schedule(50f, 50f) {
                        scene.mutate {
                            building.countDown()
                            check(release.await(10, TimeUnit.SECONDS))
                        }
                        HollowUiSurface().use { surface ->
                            surface.setContent {}
                            surface.frame(50f, 50f, 0f, 0f)
                        }
                    }
                    try {
                        check(building.await(10, TimeUnit.SECONDS))
                        publishing.countDown()
                        HollowModelManager.applyModelUpdate(modelLoc, flow, update)
                    } finally {
                        release.countDown()
                        assertNotNull(pipeline.take(50f, 50f))
                    }
                }
                try {
                    assertTrue(publishing.await(10, TimeUnit.SECONDS))
                    assertFailsWith<TimeoutException> { render.get(150, TimeUnit.MILLISECONDS) }
                    assertSame(AssetModel.EMPTY, flow.value)
                } finally {
                    release.countDown()
                    render.get(10, TimeUnit.SECONDS)
                }
                assertSame(model, flow.value)

                assertTrue(direct.sourceReady)
                assertTrue(variant.sourceReady)
                assertNotNull(direct.child("head"))
                assertNotNull(variant.child("head"))
                assertNotNull(variant.children.singleOrNull { it.name == "Badge" })
                assertNotNull(ClientModelMount.ofRoot(direct)?.findNode("head"))
                assertNotNull(ClientModelMount.ofRoot(variant)?.findNode("head"))
            }
        } finally {
            ScenePrefabs.unregister(ns)
        }
    }
}
