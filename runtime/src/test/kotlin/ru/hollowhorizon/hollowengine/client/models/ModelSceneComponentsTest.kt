package ru.hollowhorizon.hollowengine.client.models

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.client.models.bedrock.BedrockContext
import ru.hollowhorizon.hollowengine.client.models.internal.ModelTexture
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationData
import ru.hollowhorizon.hollowengine.client.models.internal.animations.interpolations.Interpolator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.extrusion.meshExtrusions
import ru.hollowhorizon.hollowengine.client.models.internal.manager.AnimatorAssets
import ru.hollowhorizon.hollowengine.client.models.internal.manager.PbrMaterials
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.modelMeshesOrNull
import ru.hollowhorizon.hollowengine.client.models.internal.v2.ClientMesh
import ru.hollowhorizon.hollowengine.client.models.internal.v2.applyRigConstraintsToPose
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.assetMeshComponentId
import ru.hollowhorizon.hollowengine.client.scene.modelAnimatorComponent
import ru.hollowhorizon.hollowengine.client.scene.mountModelFlow
import ru.hollowhorizon.hollowengine.client.ui.panels.uiPanels
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentSyncPolicy
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.Renderable
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanel
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.rl
import kotlin.test.*
import ru.hollowhorizon.hollowengine.client.models.internal.Mesh as AssetMesh
import ru.hollowhorizon.hollowengine.client.models.internal.Model as AssetModel
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelScene
import ru.hollowhorizon.hollowengine.common.attachments.components.Model as ModelSpec

class ModelSceneComponentsTest {
    private val testJson = Json { ignoreUnknownKeys = true }
    private val descriptors = listOf(
        ComponentDescriptor(
            "test:model_mesh".rl,
            Mesh::class,
            Mesh.serializer(),
            syncPolicy = ComponentSyncPolicy.SYNC
        ),
        ComponentDescriptor(
            "test:item_slot".rl,
            ItemSlot::class,
            ItemSlot.serializer(),
            syncPolicy = ComponentSyncPolicy.SYNC
        ),
        ComponentDescriptor(
            "test:ui_panel".rl,
            UiPanel::class,
            UiPanel.serializer(),
            syncPolicy = ComponentSyncPolicy.SYNC
        ),
        ComponentDescriptor(
            "test:mesh_extrusion".rl,
            MeshExtrusionSpec::class,
            MeshExtrusionSpec.serializer(),
            syncPolicy = ComponentSyncPolicy.SYNC
        ),
        ComponentDescriptor(
            "test:animator".rl,
            AnimatorComponent::class,
            AnimatorComponent.serializer(),
            syncPolicy = ComponentSyncPolicy.SYNC
        ),
        ComponentDescriptor(
            "test:ik_chain".rl,
            IkChain::class,
            IkChain.serializer(),
            syncPolicy = ComponentSyncPolicy.SYNC
        ),
    )

    @BeforeTest
    fun register() = descriptors.forEach(ComponentDescriptorRegistry::register)

    @AfterTest
    fun unregister() = descriptors.forEach { ComponentDescriptorRegistry.unregisterDescriptor(it.id) }

    @Test
    fun `asset mesh components bind per primitive, resolve typed MaterialRef without collisions, and isolate visibility`() {
        val matId = "test:neon".rl
        val collidingId = "minecraft:stone".rl
        PbrMaterials.register(matId, PbrMaterial(color = Color.fromHex("#00FF00"), emissive = true))
        PbrMaterials.register(collidingId, PbrMaterial(color = Color.fromHex("#FF0000"), emissive = true))
        try {
            val baseA = PbrMaterial(name = "body")
            val baseB = PbrMaterial(name = "eyes")
            val definition = NodeDefinition(
                index = 0,
                name = "head",
                children = mutableListOf(),
                transform = TrsTransformF(),
                mesh = AssetMesh(listOf(Primitive(material = baseA), Primitive(material = baseB)), floatArrayOf()),
            )
            renderModel(definition).use { model ->
                val bone = model.nodes.single()
                val surfaces = model.meshesOf(bone)
                assertEquals(2, surfaces.size)
                val context = model.sceneRoot.scene.context as ClientSceneContext

                val id0 = assetMeshComponentId(0)
                val id1 = assetMeshComponentId(1)
                val mesh0 = assertIs<Mesh>(bone.component(id0))
                val mesh1 = assertIs<Mesh>(bone.component(id1))
                assertEquals(MeshSource.Asset("", "head", 0), mesh0.source)
                assertEquals(MeshSource.Asset("", "head", 1), mesh1.source)
                assertEquals(MaterialRef.Model("body"), mesh0.material)
                assertEquals(MaterialRef.Model("eyes"), mesh1.material)
                assertTrue(context.hasDraws)
                assertIs<Renderable>(bone.componentLifecycle(id0))

                val versionBefore = model.appearanceVersion
                bone.setComponentEnabled(id0, false)
                assertFalse(surfaces[0].isVisible)
                assertTrue(surfaces[1].isVisible)
                assertTrue(model.appearanceVersion > versionBefore)

                bone.setComponentEnabled(id0, true)
                assertTrue(surfaces[0].isVisible)

                // Model-local slot "stone" must never accidentally match PbrMaterials["minecraft:stone"].
                bone.setComponent(id1, mesh1.copy(material = MaterialRef.Model("stone")))
                assertEquals("stone", surfaces[1].material.name)
                assertFalse(surfaces[1].material.emissive)

                // Explicit PBR asset ref resolves from PbrMaterials and refreshes when registry updates.
                bone.setComponent(id1, mesh1.copy(material = MaterialRef.Pbr(matId.toString())))
                assertEquals("body", surfaces[0].material.name)
                assertEquals(matId.toString(), surfaces[1].material.name)
                assertTrue(surfaces[1].material.emissive)
                assertEquals(1f, surfaces[1].material.color.g, 0.01f)

                PbrMaterials.register(matId, PbrMaterial(color = Color.fromHex("#0000FF"), emissive = false))
                assertFalse(surfaces[1].material.emissive)
                assertEquals(1f, surfaces[1].material.color.b, 0.01f)

                // Inline material applies directly without creating a .pbr asset file.
                bone.setComponent(
                    id1,
                    mesh1.copy(
                        material = MaterialRef.Inline(
                            texture = "test:textures/custom.png",
                            color = Color(0.25f, 0.5f, 0.75f, 1f),
                            blend = MaterialBlend.ADDITIVE,
                            doubleSided = true,
                            emissive = true,
                        ),
                    ),
                )
                assertEquals(ModelTexture.of("test:textures/custom.png".rl), surfaces[1].material.texture)
                assertEquals(PbrMaterial.Blend.ADDITIVE, surfaces[1].material.blend)
                assertTrue(surfaces[1].material.doubleSided)
                assertTrue(surfaces[1].material.emissive)

                val modA = Any()
                val modB = Any()
                assertTrue(surfaces[0].setSuppressedBy(modA, true))
                assertFalse(surfaces[0].isVisible)
                assertFalse(surfaces[0].setSuppressedBy(modB, true))
                assertFalse(surfaces[0].setSuppressedBy(modA, false))
                assertFalse(surfaces[0].isVisible)
                assertTrue(surfaces[0].setSuppressedBy(modB, false))
                assertTrue(surfaces[0].isVisible)

                val frame = RenderFrame(isPreview = true)
                context.collect(frame, Matrix4f())
                assertFalse(frame.modelMeshesOrNull()?.isEmpty ?: true)

                val empty = model.sceneRoot.create("empty")
                val extra = empty.attach(Mesh(source = MeshSource.Asset()))
                val extraRuntime = assertIs<ClientMesh>(empty.componentLifecycle(extra))
                assertFalse(extraRuntime.hasDraws)
                empty.setComponent(extra, Mesh(BuiltInMeshIds.CUBE))
                assertTrue(extraRuntime.hasDraws)
                empty.setComponent(extra, Mesh(source = MeshSource.Asset()))
                assertFalse(extraRuntime.hasDraws)
            }
        } finally {
            PbrMaterials.unregister(matId)
            PbrMaterials.unregister(collidingId)
        }
    }

    @Test
    fun `default hand bones bind item slot components with Renderable client runtimes unless overridden`() {
        val right = NodeDefinition(1, "RightHandItem", mutableListOf(), TrsTransformF())
        val left = NodeDefinition(2, "LeftHandItem", mutableListOf(), TrsTransformF())
        val root = NodeDefinition(0, "root", mutableListOf(right, left), TrsTransformF())
        renderModel(root).use { model ->
            val rightNode = checkNotNull(model.findNode("RightHandItem"))
            val leftNode = checkNotNull(model.findNode("LeftHandItem"))
            val (rightId, rightSlot) = rightNode.components.entries.single { it.value is ItemSlot }
            assertEquals(RigItemSlot.MAINHAND, (rightSlot as ItemSlot).slot)
            assertIs<Renderable>(rightNode.componentLifecycle(rightId))
            assertEquals(RigItemSlot.OFFHAND, leftNode.components.values.filterIsInstance<ItemSlot>().single().slot)

            model.rig = ModelRig(bones = mapOf("RightHandItem" to RigBone(attachments = emptyList())))
            assertTrue(rightNode.components.values.filterIsInstance<ItemSlot>().isEmpty())
            assertEquals(RigItemSlot.OFFHAND, leftNode.components.values.filterIsInstance<ItemSlot>().single().slot)
        }
    }

    @Test
    fun `Runtime annotated components bind client lifecycles on client only and update in place`() {
        Scene(ClientSceneContext()).use { scene ->
            val node = scene.create("holder")
            val panelId = node.attach(UiPanel(width = 1f, reach = 5f))
            val panelLifecycle = node.uiPanels().single()
            assertIs<Renderable>(panelLifecycle)

            node.setComponent(panelId, UiPanel(width = 2f, reach = 8f))
            assertSame(panelLifecycle, node.uiPanels().single())
            assertEquals(2f, (node.component(panelId) as UiPanel).width)

            val extrusionId = node.attach(MeshExtrusionSpec(thickness = 0.05f))
            val extrusionLifecycle = node.meshExtrusions().single()
            assertIs<Renderable>(extrusionLifecycle)
            node.setComponent(extrusionId, MeshExtrusionSpec(thickness = 0.1f))
            assertSame(extrusionLifecycle, node.meshExtrusions().single())
            assertEquals(0.1f, (node.component(extrusionId) as MeshExtrusionSpec).thickness)
        }

        Scene(SceneContext.SERVER).use { serverScene ->
            val node = serverScene.create("server_holder")
            val panelId = node.attach(UiPanel())
            assertNull(node.componentLifecycle(panelId))
            val animId = node.attach(AnimatorComponent())
            assertNull(node.componentLifecycle(animId))
        }
    }

    @Test
    fun `AnimatorComponent runs ModelAnimator natively on SceneObject and drives mounted models`() {
        val animatorAssetId = "test:animators/lift.animator".rl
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
            val definition = NodeDefinition(0, "bone", mutableListOf(), TrsTransformF())
            val asset = AssetModel(0, listOf(ModelScene(listOf(definition))), emptySet(), animations = listOf(clip))

            Scene(ClientSceneContext()).use { scene ->
                val actor = scene.create("actor")
                val geometry = scene.create("geometry")
                mountModelFlow(MutableStateFlow(asset), root = geometry).use { mount ->
                    val animId = actor.attach(AnimatorComponent(animator = animatorAssetId.toString(), target = geometry.address))
                    val animRuntime = checkNotNull(actor.modelAnimatorComponent())

                    animRuntime.advance(
                        AnimatorEvaluationContext().apply { gameTime = 0.5f },
                        frame = 1L,
                    )
                    assertEquals(2f, mount.findNode("bone")!!.localTransform.translation.y, 0.05f)

                    actor.setComponent(animId, AnimatorComponent(target = geometry.address))
                    assertSame(animRuntime, actor.modelAnimatorComponent())
                    animRuntime.advance(
                        AnimatorEvaluationContext().apply { gameTime = 1.0f },
                        frame = 2L,
                    )
                    assertEquals(0f, mount.findNode("bone")!!.localTransform.translation.y, 0.05f)
                }
            }
        } finally {
            AnimatorAssets.unregister(animatorAssetId)
        }
    }

    @Test
    fun `legacy rig model discriminator decodes directly into unified Model component`() {
        val legacyJson = """
            {
                "formatVersion": 1,
                "attachments": [
                    { "type": "hollowengine:rig/model", "id": "hat", "model": "pack:models/hat.gltf" }
                ]
            }
        """.trimIndent()
        val rig = testJson.decodeFromString(ModelRig.serializer(), legacyJson)
        val model = assertIs<ModelSpec>(rig.attachments.single())
        assertEquals("hat", model.id)
        assertEquals("pack:models/hat.gltf", model.model)
    }

    @Test
    fun `native SceneObject IK chain targets any SceneObject by SceneAddress without ModelRig entries`() {
        val hand = NodeDefinition(2, "hand", mutableListOf(), TrsTransformF().translate(0f, 1f, 0f))
        val forearm = NodeDefinition(1, "forearm", mutableListOf(hand), TrsTransformF().translate(0f, 1f, 0f))
        val shoulder = NodeDefinition(0, "shoulder", mutableListOf(forearm), TrsTransformF())
        val goalNode = NodeDefinition(3, "goal", mutableListOf(), TrsTransformF().translate(1.5f, 0.5f, 0f))
        val root = NodeDefinition(4, "root", mutableListOf(shoulder, goalNode), TrsTransformF())

        renderModel(root).use { model ->
            val handNode = checkNotNull(model.findNode("hand"))
            val goal = checkNotNull(model.findNode("goal"))
            val ikId = handNode.attach(IkChain(id = "arm_ik", bones = 2, target = goal.address))

            model.sceneInstance.resetPose()
            applyRigConstraintsToPose(model.scenePoseNodes.values, ModelRig.EMPTY, AnimatorEvaluationContext())
            model.sceneInstance.applyAuthoredConstraints()

            val reached = handNode.worldTransform.getTranslation()
            assertEquals(1.5f, reached.x, 0.1f)
            assertEquals(0.5f, reached.y, 0.1f)

            // Any external SceneObject in the same scene can also serve as the IK target.
            val external = model.sceneRoot.scene.create("external_target").apply {
                localTransform.translate(-1.2f, 1.0f, 0f)
            }
            handNode.setComponent(ikId, IkChain(id = "arm_ik", bones = 2, target = external.address))
            model.sceneInstance.resetPose()
            applyRigConstraintsToPose(model.scenePoseNodes.values, ModelRig.EMPTY, AnimatorEvaluationContext())
            model.sceneInstance.applyAuthoredConstraints()

            val reachedExternal = handNode.worldTransform.getTranslation()
            assertEquals(-1.2f, reachedExternal.x, 0.1f)
            assertEquals(1.0f, reachedExternal.y, 0.1f)
        }
    }
}
