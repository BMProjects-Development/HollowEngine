package ru.hollowhorizon.hollowengine.client.models

import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.Mesh as AssetMesh
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.client.models.internal.extrusion.meshExtrusions
import ru.hollowhorizon.hollowengine.client.models.internal.manager.PbrMaterials
import ru.hollowhorizon.hollowengine.client.models.internal.v2.assetMeshComponentId
import ru.hollowhorizon.hollowengine.client.models.internal.v2.meshModifiers
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.ui.panels.uiPanels
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentSyncPolicy
import ru.hollowhorizon.hollowengine.common.models.BuiltInMeshIds
import ru.hollowhorizon.hollowengine.common.models.ItemSlotAttachmentSpec
import ru.hollowhorizon.hollowengine.common.models.MaterialBlend
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.MeshExtrusionSpec
import ru.hollowhorizon.hollowengine.common.models.MeshSource
import ru.hollowhorizon.hollowengine.common.models.ModelRig
import ru.hollowhorizon.hollowengine.common.models.RigBone
import ru.hollowhorizon.hollowengine.common.models.RigItemSlot
import ru.hollowhorizon.hollowengine.common.scene.Renderable
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanel
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.rl
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ModelSceneComponentsTest {
    private val descriptors = listOf(
        ComponentDescriptor("test:model_mesh".rl, Mesh::class, Mesh.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
        ComponentDescriptor("test:item_slot".rl, ItemSlotAttachmentSpec::class, ItemSlotAttachmentSpec.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
        ComponentDescriptor("test:ui_panel".rl, UiPanel::class, UiPanel.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
        ComponentDescriptor("test:mesh_extrusion".rl, MeshExtrusionSpec::class, MeshExtrusionSpec.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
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
                assertFalse(context.hasDraws)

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
                assertEquals("test:textures/custom.png".rl, surfaces[1].material.texture)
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

                val extra = bone.attach(Mesh(source = MeshSource.Asset()))
                assertFalse(context.hasDraws)
                bone.setComponent(extra, Mesh(BuiltInMeshIds.CUBE))
                assertTrue(context.hasDraws)
                bone.setComponent(extra, Mesh(source = MeshSource.Asset()))
                assertFalse(context.hasDraws)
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
            val (rightId, rightSlot) = rightNode.components.entries.single { it.value is ItemSlotAttachmentSpec }
            assertEquals(RigItemSlot.MAINHAND, (rightSlot as ItemSlotAttachmentSpec).slot)
            assertIs<Renderable>(rightNode.componentLifecycle(rightId))
            assertEquals(RigItemSlot.OFFHAND, leftNode.components.values.filterIsInstance<ItemSlotAttachmentSpec>().single().slot)

            model.rig = ModelRig(bones = mapOf("RightHandItem" to RigBone(attachments = emptyList())))
            assertTrue(rightNode.components.values.filterIsInstance<ItemSlotAttachmentSpec>().isEmpty())
            assertEquals(RigItemSlot.OFFHAND, leftNode.components.values.filterIsInstance<ItemSlotAttachmentSpec>().single().slot)
        }
    }

    @Test
    fun `Runtime annotated components bind client lifecycles on client only and update in place`() {
        Scene(ClientSceneContext()).use { scene ->
            val node = scene.create("holder")
            val panelId = node.attach(UiPanel(id = "hud", width = 1f, reach = 5f))
            val panelLifecycle = node.uiPanels().single()
            assertIs<Renderable>(panelLifecycle)

            node.setComponent(panelId, UiPanel(id = "hud", width = 2f, reach = 8f))
            assertSame(panelLifecycle, node.uiPanels().single())
            assertEquals(2f, (node.component(panelId) as UiPanel).width)

            val extrusionId = node.attach(MeshExtrusionSpec(id = "layer", thickness = 0.05f))
            val extrusionLifecycle = node.meshExtrusions().single()
            assertSame(extrusionLifecycle, node.meshModifiers().single())
            node.setComponent(extrusionId, MeshExtrusionSpec(id = "layer", thickness = 0.1f))
            assertSame(extrusionLifecycle, node.meshExtrusions().single())
            assertEquals(0.1f, (node.component(extrusionId) as MeshExtrusionSpec).thickness)
        }

        Scene(SceneContext.SERVER).use { serverScene ->
            val node = serverScene.create("server_holder")
            val panelId = node.attach(UiPanel(id = "hud"))
            assertNull(node.componentLifecycle(panelId))
        }
    }
}
