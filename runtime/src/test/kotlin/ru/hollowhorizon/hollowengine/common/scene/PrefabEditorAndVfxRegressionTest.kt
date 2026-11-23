package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.coroutines.flow.MutableStateFlow
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.TagParser
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.ensureModelsReady
import ru.hollowhorizon.hollowengine.client.scene.modelMountOf
import ru.hollowhorizon.hollowengine.client.scene.testModelFlowResolver
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.client.vfx.SceneVfx
import ru.hollowhorizon.hollowengine.client.vfx.vfx
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentSyncPolicy
import ru.hollowhorizon.hollowengine.common.attachments.components.Model
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.ItemSlot
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.VfxComponent
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import ru.hollowhorizon.hollowengine.client.models.internal.Mesh as AssetMesh
import ru.hollowhorizon.hollowengine.client.models.internal.Model as AssetModel
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelScene

class PrefabEditorAndVfxRegressionTest {
    private val namespace = "test_prefab_vfx"
    private val stored = LinkedHashMap<ResourceLocation, ScenePrefab>()
    private val prefabSource = object : PrefabSource {
        override val namespace: String = this@PrefabEditorAndVfxRegressionTest.namespace
        override fun list() = stored.keys.toList()
        override fun read(id: ResourceLocation): ScenePrefab? = stored[id]
    }
    private val descriptors = listOf(
        ComponentDescriptor("hollowengine:rig/vfx".rl, VfxComponent::class, VfxComponent.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
        ComponentDescriptor("test:vfx_reg_mesh".rl, Mesh::class, Mesh.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
        ComponentDescriptor("test:vfx_reg_item_slot".rl, ItemSlot::class, ItemSlot.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
        ComponentDescriptor("test:vfx_reg_model".rl, Model::class, Model.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
    )
    private val registered = ArrayList<ResourceLocation>()

    @BeforeTest
    fun setUp() {
        ModelPrefabImporter.ensureArmatureDescriptor()
        for (descriptor in descriptors) {
            if (ComponentDescriptorRegistry.descriptorOrNull(descriptor.id) == null &&
                ComponentDescriptorRegistry.descriptorOrNull(descriptor.value) == null
            ) {
                ComponentDescriptorRegistry.register(descriptor)
                registered += descriptor.id
            }
        }
        ScenePrefabs.register(prefabSource)
    }

    @AfterTest
    fun tearDown() {
        ModelPrefabImporter.testModelResolver = null
        testModelFlowResolver = null
        ModelPrefabImporter.invalidate()
        ScenePrefabs.unregister(namespace)
        stored.clear()
        registered.forEach(ComponentDescriptorRegistry::unregisterDescriptor)
        registered.clear()
    }

    private fun assetMesh(materialName: String) = AssetMesh(
        listOf(Primitive(material = PbrMaterial().apply { name = materialName })),
        floatArrayOf(),
    )

    private fun handsModel(): AssetModel = AssetModel(
        0,
        listOf(
            ModelScene(
                listOf(
                    NodeDefinition(
                        0,
                        "Body",
                        mutableListOf(
                            NodeDefinition(1, "RightHandItem", mutableListOf(), TrsTransformF(), mesh = assetMesh("hand")),
                            NodeDefinition(2, "LeftHandItem", mutableListOf(), TrsTransformF(), mesh = assetMesh("hand")),
                        ),
                        TrsTransformF(),
                    ),
                ),
            ),
        ),
        emptySet(),
    )

    private fun encodeComponent(value: Any, enabled: Boolean = true): CompoundTag =
        checkNotNull(SceneComponentData.encode(value, enabled, syncOnly = false))

    private fun writeSnbt(prefab: ScenePrefab): ByteArray =
        ByteArrayOutputStream().also { prefab.write(it) }.toByteArray()

    @Test
    fun `HollowIdePrefabDocument re-applies authored VFX ops without duplicating them when async base model loads`() {
        val modelLoc = "$namespace:models/hands.gltf"
        val flow = MutableStateFlow(AssetModel.EMPTY)
        testModelFlowResolver = { loc -> if (loc == modelLoc) flow else null }

        val rightId = UUID.nameUUIDFromBytes("vfx-right".toByteArray())
        val leftId = UUID.nameUUIDFromBytes("vfx-left".toByteArray())
        val rightPath = listOf(ScenePathSegment("Body"), ScenePathSegment("RightHandItem"))
        val leftPath = listOf(ScenePathSegment("Body"), ScenePathSegment("LeftHandItem"))

        val initial = ScenePrefab.of(
            base = modelLoc,
            ops = listOf(
                PrefabOp.SetComponent(rightPath, rightId, encodeComponent(VfxComponent(effect = "$namespace:vfx/right.vfx"))),
                PrefabOp.SetComponent(leftPath, leftId, encodeComponent(VfxComponent(effect = "$namespace:vfx/left.vfx"))),
            ),
        )

        HollowIdePrefabDocument(writeSnbt(initial)).use { doc ->
            assertFalse(doc.root.sourceReady)
            assertTrue(doc.diagnostics.isEmpty())
            assertEquals(2, doc.prefab.ops.size)
            val initialRevision = doc.revision

            flow.value = handsModel()
            doc.root.ensureModelsReady()

            assertTrue(doc.root.sourceReady)
            assertTrue(doc.revision > initialRevision)
            assertTrue(doc.diagnostics.isEmpty())
            assertFalse(doc.isModified)

            val rightNode = assertNotNull(doc.root.resolveRelative(rightPath))
            val leftNode = assertNotNull(doc.root.resolveRelative(leftPath))
            assertTrue(rightNode.modelVisible)
            assertTrue(leftNode.modelVisible)
            assertEquals(VfxComponent(effect = "$namespace:vfx/right.vfx"), rightNode.component(rightId))
            assertEquals(VfxComponent(effect = "$namespace:vfx/left.vfx"), leftNode.component(leftId))

            val encoded = doc.encode()
            val savedText = encoded.decodeToString()
            assertFalse(savedText.contains("mounts: 1b"))
            val reparsed = ScenePrefab.read(encoded.inputStream())
            assertEquals(modelLoc, reparsed.base)
            assertEquals(2, reparsed.ops.size)
        }
    }

    @Test
    fun `HollowIdePrefabDocument rejects edits targeting legacy isModelMount geometry children`() {
        val modelLoc = "$namespace:models/hands.gltf"
        val flow = MutableStateFlow(handsModel())
        testModelFlowResolver = { loc -> if (loc == modelLoc) flow else null }

        HollowIdePrefabDocument(writeSnbt(ScenePrefab.empty())).use { doc ->
            val modelCompId = UUID.randomUUID()
            assertTrue(
                doc.edit(
                    SceneEdit.Component(
                        doc.root.address,
                        modelCompId,
                        null,
                        encodeComponent(Model(model = modelLoc)),
                    ),
                ),
            )
            val mount = assertNotNull(doc.root.modelMountOf(modelCompId))
            mount.ensureReady()
            val mountedHand = assertNotNull(mount.findNode("RightHandItem"))
            assertTrue(generateSequence(mountedHand) { it.physicalParent }.any { it.isModelMount })

            val vfxId = UUID.randomUUID()
            val opsBefore = doc.prefab.ops.size
            assertFalse(
                doc.edit(
                    SceneEdit.Component(
                        mountedHand.address,
                        vfxId,
                        null,
                        encodeComponent(VfxComponent(effect = "$namespace:vfx/test.vfx")),
                    ),
                ),
            )
            assertEquals(opsBefore, doc.prefab.ops.size)
            assertNull(mountedHand.component(vfxId))
        }
    }

    @Test
    fun `model-based prefab activates both hand VFX components on client async load and server spawn`() {
        val modelLoc = "$namespace:models/hands.gltf"
        val prefabId = "$namespace:dual_hands_vfx".rl
        val rightId = UUID.nameUUIDFromBytes("hand-vfx-r".toByteArray())
        val leftId = UUID.nameUUIDFromBytes("hand-vfx-l".toByteArray())
        val rightPath = listOf(ScenePathSegment("Body"), ScenePathSegment("RightHandItem"))
        val leftPath = listOf(ScenePathSegment("Body"), ScenePathSegment("LeftHandItem"))

        stored[prefabId] = ScenePrefab.of(
            base = modelLoc,
            ops = listOf(
                PrefabOp.SetComponent(rightPath, rightId, encodeComponent(VfxComponent(effect = "$namespace:vfx/flame_r.vfx"))),
                PrefabOp.SetComponent(leftPath, leftId, encodeComponent(VfxComponent(effect = "$namespace:vfx/flame_l.vfx"))),
            ),
        )

        val model = handsModel()
        ModelPrefabImporter.testModelResolver = { loc -> if (loc == modelLoc) model else null }
        Scene(SceneContext.SERVER).use { serverScene ->
            val entityRoot = serverScene.create("entity")
            entityRoot.setSceneSource(SceneSource(prefabId.toString()))
            assertTrue(entityRoot.sourceReady)
            assertEquals(
                VfxComponent(effect = "$namespace:vfx/flame_r.vfx"),
                entityRoot.resolveRelative(rightPath)?.component(rightId),
            )
            assertEquals(
                VfxComponent(effect = "$namespace:vfx/flame_l.vfx"),
                entityRoot.resolveRelative(leftPath)?.component(leftId),
            )
        }
        ModelPrefabImporter.testModelResolver = null
        ModelPrefabImporter.invalidate()

        val flow = MutableStateFlow(AssetModel.EMPTY)
        testModelFlowResolver = { loc -> if (loc == modelLoc) flow else null }
        ClientSceneContext.registerSystem(VfxComponent::class, ::SceneVfx).use {
            val clientContext = ClientSceneContext()
            Scene(clientContext).use { clientScene ->
                val entityRoot = clientScene.create("entity")
                entityRoot.setSceneSource(SceneSource(prefabId.toString()))
                assertFalse(entityRoot.sourceReady)
                assertFalse(clientContext.vfx?.hasDraws == true)

                flow.value = model
                entityRoot.ensureModelsReady()

                assertTrue(entityRoot.sourceReady)
                assertTrue(clientContext.vfx?.hasDraws == true)
                val rightNode = assertNotNull(entityRoot.resolveRelative(rightPath))
                val leftNode = assertNotNull(entityRoot.resolveRelative(leftPath))
                assertTrue(rightNode.modelVisible)
                assertTrue(leftNode.modelVisible)
                assertTrue(rightNode.enabledInHierarchy)
                assertTrue(leftNode.enabledInHierarchy)
                assertEquals(VfxComponent(effect = "$namespace:vfx/flame_r.vfx"), rightNode.component(rightId))
                assertEquals(VfxComponent(effect = "$namespace:vfx/flame_l.vfx"), leftNode.component(leftId))
            }
        }
    }

    @Test
    fun `ScenePrefab write omits null base and mounts while still reading legacy 1b markers`() {
        val emptyBytes = writeSnbt(ScenePrefab.empty())
        val tag = TagParser.parseTag(emptyBytes.decodeToString())
        assertFalse(tag.contains("base"))
        assertFalse(tag.contains("mounts"))
        val decoded = ScenePrefab.read(emptyBytes.inputStream())
        assertNull(decoded.base)
        assertNull(decoded.mounts)
        assertTrue(decoded.ops.isEmpty())

        val legacyNullSnbt = """
            {
              base: 1b,
              mounts: 1b,
              ops: []
            }
        """.trimIndent()
        val legacyParsed = ScenePrefab.read(legacyNullSnbt.byteInputStream())
        assertNull(legacyParsed.base)
        assertNull(legacyParsed.mounts)
        assertTrue(legacyParsed.ops.isEmpty())
    }
}
