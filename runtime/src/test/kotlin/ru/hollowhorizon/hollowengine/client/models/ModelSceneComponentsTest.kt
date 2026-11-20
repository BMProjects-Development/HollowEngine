package ru.hollowhorizon.hollowengine.client.models

import ru.hollowhorizon.hollowengine.client.models.internal.Material
import ru.hollowhorizon.hollowengine.client.models.internal.Mesh as AssetMesh
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.client.models.internal.extrusion.meshExtrusions
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.SceneMeshes
import ru.hollowhorizon.hollowengine.client.scene.meshes
import ru.hollowhorizon.hollowengine.client.ui.panels.uiPanels
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentSyncPolicy
import ru.hollowhorizon.hollowengine.common.models.ItemSlotAttachmentSpec
import ru.hollowhorizon.hollowengine.common.models.MaterialOverride
import ru.hollowhorizon.hollowengine.common.models.MaterialSource
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.MeshExtrusionSpec
import ru.hollowhorizon.hollowengine.common.models.MeshShape
import ru.hollowhorizon.hollowengine.common.models.MeshSource
import ru.hollowhorizon.hollowengine.common.models.ModelRig
import ru.hollowhorizon.hollowengine.common.models.RigBone
import ru.hollowhorizon.hollowengine.common.models.RigItemSlot
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanelAttachmentSpec
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.rl
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ModelSceneComponentsTest {
    private val descriptors = listOf(
        ComponentDescriptor(
            "test:model_mesh".rl,
            Mesh::class,
            Mesh.serializer(),
            syncPolicy = ComponentSyncPolicy.SYNC
        ),
        ComponentDescriptor(
            "test:material_override".rl,
            MaterialOverride::class,
            MaterialOverride.serializer(),
            syncPolicy = ComponentSyncPolicy.SYNC
        ),
        ComponentDescriptor(
            "test:item_slot".rl,
            ItemSlotAttachmentSpec::class,
            ItemSlotAttachmentSpec.serializer(),
            syncPolicy = ComponentSyncPolicy.SYNC
        ),
        ComponentDescriptor(
            "test:ui_panel".rl,
            UiPanelAttachmentSpec::class,
            UiPanelAttachmentSpec.serializer(),
            syncPolicy = ComponentSyncPolicy.SYNC
        ),
        ComponentDescriptor(
            "test:mesh_extrusion".rl,
            MeshExtrusionSpec::class,
            MeshExtrusionSpec.serializer(),
            syncPolicy = ComponentSyncPolicy.SYNC
        ),
    )

    @BeforeTest
    fun register() = descriptors.forEach(ComponentDescriptorRegistry::register)

    @AfterTest
    fun unregister() = descriptors.forEach { ComponentDescriptorRegistry.unregisterDescriptor(it.id) }

    @Test
    fun `asset mesh component controls surface visibility without triggering primitive draw system`() {
        ClientSceneContext.registerSystem(Mesh::class, ::SceneMeshes).use {
            val baseMaterial = Material(name = "body")
            val definition = NodeDefinition(
                index = 0,
                name = "head",
                children = mutableListOf(),
                transform = TrsTransformF(),
                mesh = AssetMesh(listOf(Primitive(material = baseMaterial)), floatArrayOf()),
            )
            renderModel(definition).use { model ->
                val bone = model.nodes.single()
                val surface = model.meshesOf(bone).single()
                val context = model.sceneRoot.scene.context as ClientSceneContext

                val (meshId, meshValue) = bone.components.entries.single { it.value is Mesh }
                assertIs<MeshSource.Asset>((meshValue as Mesh).source)
                assertTrue(surface.isVisible)
                assertFalse(context.hasDraws)
                assertFalse(context.meshes?.hasDraws == true)

                val versionBefore = model.appearanceVersion
                bone.setComponentEnabled(meshId, false)
                assertFalse(surface.isVisible)
                assertTrue(model.appearanceVersion > versionBefore)

                bone.setComponentEnabled(meshId, true)
                assertTrue(surface.isVisible)

                // Switching a Mesh component to a primitive activates SceneMeshes; switching back removes it.
                val extra = bone.attach(Mesh(source = MeshSource.Asset()))
                assertFalse(context.hasDraws)
                bone.setComponent(extra, Mesh(shape = MeshShape.CUBE))
                assertTrue(context.hasDraws)
                bone.setComponent(extra, Mesh(source = MeshSource.Asset()))
                assertFalse(context.hasDraws)
            }
        }
    }

    @Test
    fun `material override component resolves and reverts surface materials dynamically`() {
        val baseMaterial = Material(name = "body", color = Color(1f, 1f, 1f))
        val definition = NodeDefinition(
            index = 0,
            name = "head",
            children = mutableListOf(),
            transform = TrsTransformF(),
            mesh = AssetMesh(listOf(Primitive(material = baseMaterial)), floatArrayOf()),
        )
        renderModel(definition).use { model ->
            val bone = model.nodes.single()
            val surface = model.meshesOf(bone).single()
            assertEquals("body", surface.material.name)

            model.rig = ModelRig(
                materials = mapOf(
                    "glow" to MaterialSource.Texture("test:textures/glow.png".rl, color = "#FF0000"),
                    "ice" to MaterialSource.Texture("test:textures/ice.png".rl, color = "#0000FF"),
                ),
                bones = mapOf("head" to RigBone(material = "glow")),
            )
            val updatedSurface = model.meshesOf(bone).single()
            val (overrideId, overrideValue) = bone.components.entries.single { it.value is MaterialOverride }
            assertEquals("glow", (overrideValue as MaterialOverride).material)
            assertEquals("glow", updatedSurface.material.name)
            assertEquals(1f, updatedSurface.material.color.r, 0.01f)
            assertEquals(0f, updatedSurface.material.color.b, 0.01f)

            val versionBefore = model.appearanceVersion
            bone.setComponent(overrideId, MaterialOverride(material = "ice"))
            assertEquals("ice", updatedSurface.material.name)
            assertEquals(0f, updatedSurface.material.color.r, 0.01f)
            assertEquals(1f, updatedSurface.material.color.b, 0.01f)
            assertTrue(model.appearanceVersion > versionBefore)

            bone.setComponentEnabled(overrideId, false)
            assertEquals("body", updatedSurface.material.name)
        }
    }

    @Test
    fun `default hand bones bind item slot components unless overridden by rig`() {
        val right = NodeDefinition(1, "RightHandItem", mutableListOf(), TrsTransformF())
        val left = NodeDefinition(2, "LeftHandItem", mutableListOf(), TrsTransformF())
        val root = NodeDefinition(0, "root", mutableListOf(right, left), TrsTransformF())
        renderModel(root).use { model ->
            val rightNode = checkNotNull(model.findNode("RightHandItem"))
            val leftNode = checkNotNull(model.findNode("LeftHandItem"))
            assertEquals(
                RigItemSlot.MAINHAND,
                rightNode.components.values.filterIsInstance<ItemSlotAttachmentSpec>().single().slot
            )
            assertEquals(
                RigItemSlot.OFFHAND,
                leftNode.components.values.filterIsInstance<ItemSlotAttachmentSpec>().single().slot
            )

            model.rig = ModelRig(bones = mapOf("RightHandItem" to RigBone(attachments = emptyList())))
            assertTrue(rightNode.components.values.filterIsInstance<ItemSlotAttachmentSpec>().isEmpty())
            assertEquals(
                RigItemSlot.OFFHAND,
                leftNode.components.values.filterIsInstance<ItemSlotAttachmentSpec>().single().slot
            )
        }
    }

    @Test
    fun `ui panel and mesh extrusion update in place without recreating client lifecycles`() {
        Scene(ClientSceneContext()).use { scene ->
            val node = scene.create("holder")
            val panelId = node.attach(UiPanelAttachmentSpec(id = "hud", width = 1f, reach = 5f))
            val panelLifecycle = node.uiPanels().single()
            node.setComponent(panelId, UiPanelAttachmentSpec(id = "hud", width = 2f, reach = 8f))
            assertSame(panelLifecycle, node.uiPanels().single())
            assertEquals(2f, (node.component(panelId) as UiPanelAttachmentSpec).width)

            val extrusionId = node.attach(MeshExtrusionSpec(id = "layer", thickness = 0.05f))
            val extrusionLifecycle = node.meshExtrusions().single()
            node.setComponent(extrusionId, MeshExtrusionSpec(id = "layer", thickness = 0.1f))
            assertSame(extrusionLifecycle, node.meshExtrusions().single())
            assertEquals(0.1f, (node.component(extrusionId) as MeshExtrusionSpec).thickness)
        }
    }
}
