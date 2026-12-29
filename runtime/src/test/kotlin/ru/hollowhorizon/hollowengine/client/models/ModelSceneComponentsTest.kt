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
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.modelMeshesOrNull
import ru.hollowhorizon.hollowengine.client.models.internal.v2.ClientMesh
import ru.hollowhorizon.hollowengine.client.models.internal.v2.applyRigConstraintsToPose
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.render.collectDraws
import ru.hollowhorizon.hollowengine.client.render.hasDraws
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.sceneAnimatorComponent
import ru.hollowhorizon.hollowengine.client.scene.mountModelFlow
import ru.hollowhorizon.hollowengine.client.ui.panels.uiPanels
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.common.scene.ComponentRegistry
import ru.hollowhorizon.hollowengine.common.scene.Renderable
import ru.hollowhorizon.hollowengine.common.scene.addComponent
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanel
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.api.schema.ComponentCodec
import ru.hollowhorizon.hollowengine.common.scene.edited
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.rl
import kotlin.test.*
import ru.hollowhorizon.hollowengine.client.models.internal.Mesh as AssetMesh
import ru.hollowhorizon.hollowengine.client.models.internal.Model as AssetModel
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelScene

class ModelSceneComponentsTest {
    private val types = listOf(
        "test:model_mesh".rl to Mesh::class,
        "test:animator".rl to AnimatorComponent::class,
        "test:ik_chain".rl to IkChain::class,
    )

    private val annotatedTypes = listOf(MaterialInstance::class.java, ItemSlot::class.java, UiPanel::class.java, MeshExtrusionSpec::class.java)
    private val annotatedHandles = mutableListOf<ExtensionHandle>()

    @BeforeTest
    fun register() {
        annotatedTypes.forEach { annotatedHandles += ComponentRegistry.registerAnnotated(it) }
        types.forEach { (id, type) -> ComponentRegistry.register(id, type, synced = true) }
    }

    @AfterTest
    fun unregister() {
        types.forEach { (id, _) -> ComponentRegistry.unregister(id) }
        annotatedHandles.forEach { it.close() }
        annotatedHandles.clear()
    }

    @Test
    fun `asset mesh components bind per primitive, resolve typed MaterialRef without collisions, and isolate visibility`() {
        val matId = "test:materials/neon.material"
        fun material(tint: List<Float>) = ShaderGraph(
            properties = listOf(ShaderGraphProperty("Tint", ShaderType.COLOR, tint)),
        )
        ShaderMaterials.changed(matId, material(listOf(0f, 1f, 0f, 1f)))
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
                val body = assertIs<MaterialRef.Instance>(mesh0.material)
                val eyes = assertIs<MaterialRef.Instance>(mesh1.material)
                assertNotEquals(body, eyes)
                assertEquals("body", body.target.resolve<MaterialInstance>(bone)?.name)
                assertEquals("eyes", eyes.target.resolve<MaterialInstance>(bone)?.name)
                assertTrue(model.sceneRoot.scene.hasDraws)
                assertIs<Renderable>(bone.component(id0))

                val versionBefore = model.appearanceVersion
                bone.setComponentEnabled(id0, false)
                assertFalse(surfaces[0].isVisible)
                assertTrue(surfaces[1].isVisible)
                assertTrue(model.appearanceVersion > versionBefore)

                bone.setComponentEnabled(id0, true)
                assertTrue(surfaces[0].isVisible)

                val eyeSlot = assertNotNull(eyes.target.resolve<MaterialInstance>(bone))
                eyeSlot.name = matId
                assertEquals(matId, surfaces[1].material.name)
                assertEquals(Color.WHITE, surfaces[1].material.color)

                bone.setComponent(id1, mesh1.edited { material = MaterialRef.Resource(matId) })
                assertEquals("body", surfaces[0].material.name)
                assertEquals(matId, surfaces[1].material.surface.graph)
                assertEquals(1f, surfaces[1].material.color.g, 0.01f)

                ShaderMaterials.changed(matId, material(listOf(0f, 0f, 1f, 1f)))
                assertEquals(1f, surfaces[1].material.color.b, 0.01f)

                val spec = MaterialSpec(
                    textures = mapOf("Albedo" to TextureSource.Asset("test:textures/custom.png")),
                    colors = mapOf("Tint" to Color(0.25f, 0.5f, 0.75f, 1f)),
                    state = MaterialState(blend = MaterialBlend.ADDITIVE, cull = false),
                )
                bone.setComponent(id1, mesh1.edited { material = MaterialRef.Inline(spec) })
                assertEquals(ModelTexture.of("test:textures/custom.png".rl), surfaces[1].material.texture)
                assertEquals(MaterialBlend.ADDITIVE, surfaces[1].material.blend)
                assertTrue(surfaces[1].material.doubleSided)
                val before = surfaces[1].material
                val replacement = spec.copy(colors = mapOf("Tint" to Color.BLACK))
                bone.setComponent(id1, mesh1.edited { material = MaterialRef.Inline(replacement) })
                assertEquals(Color.BLACK, surfaces[1].material.color)
                assertEquals(spec.colors["Tint"], before.color)
                assertFalse(before.surface.state.cull == true)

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
                model.sceneRoot.scene.collectDraws(frame, Matrix4f())
                assertFalse(frame.modelMeshesOrNull()?.isEmpty ?: true)

                val empty = model.sceneRoot.create("empty")
                val extra = empty.attach(Mesh(source = MeshSource.Asset()))
                val extraRuntime = assertIs<ClientMesh>(empty.component(extra))
                assertFalse(extraRuntime.hasDraws)
                empty.setComponent(extra, Mesh(BuiltInMeshIds.CUBE))
                assertTrue(extraRuntime.hasDraws)
                empty.setComponent(extra, Mesh(source = MeshSource.Asset()))
                assertFalse(extraRuntime.hasDraws)
            }
        } finally {
            ShaderMaterials.changed(matId, null)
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
            assertIs<Renderable>(rightSlot)
            assertEquals(RigItemSlot.OFFHAND, leftNode.components.values.filterIsInstance<ItemSlot>().single().slot)

            rightNode.detach(rightId)
            assertTrue(rightNode.components.values.filterIsInstance<ItemSlot>().isEmpty())
            assertEquals(RigItemSlot.OFFHAND, leftNode.components.values.filterIsInstance<ItemSlot>().single().slot)
        }
    }

    @Test
    fun `Runtime annotated components bind client lifecycles on client only and update in place`() {
        Scene(ClientSceneContext()).use { scene ->
            val node = scene.create("holder")
            val panel = node.addComponent<UiPanel> { width = 1f; reach = 5f }
            val panelId = panel.componentId
            val panelLifecycle = node.uiPanels().single()
            assertIs<Renderable>(panelLifecycle)

            node.setComponent(panelId, UiPanel(width = 2f, reach = 8f))
            assertSame(panelLifecycle, node.uiPanels().single())
            assertEquals(2f, (node.component(panelId) as UiPanel).width)

            node.attach(Mesh(BuiltInMeshIds.CUBE))
            val extrusion = node.addComponent<MeshExtrusionSpec> { thickness = 0.05f }
            val extrusionId = extrusion.componentId
            val extrusionLifecycle = node.meshExtrusions().single()
            assertIs<Renderable>(extrusionLifecycle)
            node.setComponent(extrusionId, MeshExtrusionSpec(thickness = 0.1f))
            assertSame(extrusionLifecycle, node.meshExtrusions().single())
            assertEquals(0.1f, (node.component(extrusionId) as MeshExtrusionSpec).thickness)
        }

        Scene(SceneContext.SERVER).use { serverScene ->
            val node = serverScene.create("server_holder")
            val panel = node.addComponent<UiPanel>()
            assertFalse(panel is Renderable)
            node.attach(Mesh(BuiltInMeshIds.CUBE))
            val extrusion = node.addComponent<MeshExtrusionSpec>()
            assertFalse(extrusion is Renderable)
            val animId = node.attach(AnimatorComponent())
            assertIs<ServerSceneAnimator>(node.component(animId))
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
                    val animRuntime = checkNotNull(actor.sceneAnimatorComponent())

                    animRuntime.advance(
                        AnimatorEvaluationContext().apply { gameTime = 0.5f },
                        frame = 1L,
                    )
                    assertEquals(2f, mount.findNode("bone")!!.localTransform.translation.y, 0.05f)

                    actor.setComponent(animId, AnimatorComponent(target = geometry.address))
                    assertSame(animRuntime, actor.sceneAnimatorComponent())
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
    fun `native SceneObject IK chain targets any SceneObject by SceneAddress without ModelRig entries`() {
        val hand = NodeDefinition(2, "hand", mutableListOf(), TrsTransformF().translate(0f, 1f, 0f))
        val forearm = NodeDefinition(1, "forearm", mutableListOf(hand), TrsTransformF().translate(0f, 1f, 0f))
        val shoulder = NodeDefinition(0, "shoulder", mutableListOf(forearm), TrsTransformF())
        val goalNode = NodeDefinition(3, "goal", mutableListOf(), TrsTransformF().translate(1.5f, 0.5f, 0f))
        val root = NodeDefinition(4, "root", mutableListOf(shoulder, goalNode), TrsTransformF())

        renderModel(root).use { model ->
            val handNode = checkNotNull(model.findNode("hand"))
            val goal = checkNotNull(model.findNode("goal"))
            val ikId = handNode.attach(IkChain(bones = 2, target = goal.address))

            model.sceneInstance.resetPose()
            applyRigConstraintsToPose(model.scenePoseNodes.values, AnimatorEvaluationContext())
            model.sceneInstance.applyAuthoredConstraints()

            val reached = handNode.worldTransform.getTranslation()
            assertEquals(1.5f, reached.x, 0.1f)
            assertEquals(0.5f, reached.y, 0.1f)

            // Any external SceneObject in the same scene can also serve as the IK target.
            val external = model.sceneRoot.scene.create("external_target").apply {
                localTransform.translate(-1.2f, 1.0f, 0f)
            }
            handNode.setComponent(ikId, IkChain(bones = 2, target = external.address))
            model.sceneInstance.resetPose()
            applyRigConstraintsToPose(model.scenePoseNodes.values, AnimatorEvaluationContext())
            model.sceneInstance.applyAuthoredConstraints()

            val reachedExternal = handNode.worldTransform.getTranslation()
            assertEquals(-1.2f, reachedExternal.x, 0.1f)
            assertEquals(1.0f, reachedExternal.y, 0.1f)
        }
    }
}
