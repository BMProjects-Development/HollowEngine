package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.coroutines.flow.MutableStateFlow
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.TagParser
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.testModelFlowResolver
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.client.vfx.vfxEffects
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentSyncPolicy
import ru.hollowhorizon.hollowengine.common.attachments.components.Model
import ru.hollowhorizon.hollowengine.common.models.ItemSlot
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.ModelArmature
import ru.hollowhorizon.hollowengine.common.models.ModelAssetProvider
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter
import ru.hollowhorizon.hollowengine.common.models.hasModelArmature
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.VfxEmission
import ru.hollowhorizon.hollowengine.common.vfx.VfxEmitterSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxValue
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
        ComponentDescriptor("test:vfx_reg_mesh".rl, Mesh::class, Mesh.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
        ComponentDescriptor(ModelArmature.TYPE_ID, ModelArmature::class, ModelArmature.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
        ComponentDescriptor("test:vfx_reg_item_slot".rl, ItemSlot::class, ItemSlot.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
    )
    private val registered = ArrayList<ResourceLocation>()
    private val annotatedHandles = ArrayList<ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle>()

    @BeforeTest
    fun setUp() {
        if (ComponentDescriptorRegistry.descriptorOrNull(VfxEmitterSpec::class) == null) {
            annotatedHandles += ComponentDescriptorRegistry.registerAnnotated(VfxEmitterSpec::class.java)
        }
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
        testModelFlowResolver = null
        ModelPrefabImporter.invalidate()
        ScenePrefabs.unregister(namespace)
        stored.clear()
        annotatedHandles.forEach { it.close() }
        annotatedHandles.clear()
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

        val rightSpec = VfxEmitterSpec(emission = VfxEmission(rate = VfxValue.Const(10f), duration = 2f))
        val leftSpec = VfxEmitterSpec(emission = VfxEmission(rate = VfxValue.Const(20f), duration = 3f))
        val initial = ScenePrefab.of(
            base = modelLoc,
            ops = listOf(
                PrefabOp.SetComponent(rightPath, rightId, encodeComponent(rightSpec)),
                PrefabOp.SetComponent(leftPath, leftId, encodeComponent(leftSpec)),
            ),
        )

        HollowIdePrefabDocument(writeSnbt(initial)).use { doc ->
            assertFalse(doc.root.sourceReady)
            assertTrue(doc.diagnostics.isEmpty())
            assertEquals(2, doc.prefab.ops.size)
            val initialRevision = doc.revision

            flow.value = handsModel()
            HollowModelManager.notifyModelPublished(modelLoc.rl)

            assertTrue(doc.root.sourceReady)
            assertTrue(doc.revision > initialRevision)
            assertTrue(doc.diagnostics.isEmpty())
            assertFalse(doc.isModified)

            val rightNode = assertNotNull(doc.root.resolveRelative(rightPath))
            val leftNode = assertNotNull(doc.root.resolveRelative(leftPath))
            assertTrue(rightNode.isVisible)
            assertTrue(leftNode.isVisible)
            assertEquals(rightSpec, rightNode.component(rightId))
            assertEquals(leftSpec, leftNode.component(leftId))

            val encoded = doc.encode()
            val savedText = encoded.decodeToString()
            assertFalse(savedText.contains("mounts: 1b"))
            val reparsed = ScenePrefab.read(encoded.inputStream())
            assertEquals(modelLoc, reparsed.base)
            assertEquals(2, reparsed.ops.size)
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
        val rightSpec = VfxEmitterSpec(emission = VfxEmission(rate = VfxValue.Const(10f), duration = 2f))
        val leftSpec = VfxEmitterSpec(emission = VfxEmission(rate = VfxValue.Const(25f), duration = 4f))

        stored[prefabId] = ScenePrefab.of(
            base = modelLoc,
            ops = listOf(
                PrefabOp.SetComponent(rightPath, rightId, encodeComponent(rightSpec)),
                PrefabOp.SetComponent(leftPath, leftId, encodeComponent(leftSpec)),
            ),
        )

        val model = handsModel()
        ModelPrefabImporter.setProvider(ModelAssetProvider { loc -> if (loc.toString() == modelLoc) model else null }).use {
            Scene(SceneContext.SERVER).use { serverScene ->
                val entityRoot = serverScene.create("entity")
                entityRoot.setSceneSource(SceneSource(prefabId.toString()))
                assertTrue(entityRoot.sourceReady)
                assertEquals(
                    rightSpec,
                    entityRoot.resolveRelative(rightPath)?.component(rightId),
                )
                assertEquals(
                    leftSpec,
                    entityRoot.resolveRelative(leftPath)?.component(leftId),
                )
            }
        }

        val flow = MutableStateFlow(AssetModel.EMPTY)
        testModelFlowResolver = { loc -> if (loc == modelLoc) flow else null }
        val clientContext = ClientSceneContext()
        Scene(clientContext).use { clientScene ->
            val entityRoot = clientScene.create("entity")
            entityRoot.setSceneSource(SceneSource(prefabId.toString()))
            assertFalse(entityRoot.sourceReady)
            assertFalse(clientScene.vfxEffects?.hasDraws == true)

            flow.value = model
            HollowModelManager.notifyModelPublished(modelLoc.rl)

            assertTrue(entityRoot.sourceReady)
            assertTrue(clientScene.vfxEffects?.hasDraws == true)
            val rightNode = assertNotNull(entityRoot.resolveRelative(rightPath))
            val leftNode = assertNotNull(entityRoot.resolveRelative(leftPath))
            assertTrue(rightNode.isVisible)
            assertTrue(leftNode.isVisible)
            assertTrue(rightNode.enabled)
            assertTrue(leftNode.enabled)
            assertEquals(rightSpec, rightNode.component(rightId))
            assertEquals(leftSpec, leftNode.component(leftId))
        }
    }

    @Test
    fun `ScenePrefab write omits null base while still reading legacy 1b markers`() {
        val emptyBytes = writeSnbt(ScenePrefab.empty())
        val tag = TagParser.parseTag(emptyBytes.decodeToString())
        assertFalse(tag.contains("base"))
        assertFalse(tag.contains("mounts"))
        val decoded = ScenePrefab.read(emptyBytes.inputStream())
        assertNull(decoded.base)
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
        assertTrue(legacyParsed.ops.isEmpty())
    }

    @Test
    fun `SceneTreeData migrates legacy hollowengine model component onto SceneSource`() {
        val modelLoc = "$namespace:models/hands.gltf"
        val model = handsModel()
        ModelPrefabImporter.setProvider(ModelAssetProvider { loc -> if (loc.toString() == modelLoc) model else null }).use {
            val modelEntryId = UUID.randomUUID()
            val legacyEntry = CompoundTag().apply {
                putString("type", "hollowengine:model")
                putBoolean("enabled", true)
                put("data", NBTFormat.serialize(Model.serializer(), Model(model = modelLoc)))
            }
            val legacyTag = CompoundTag().apply {
                put("components", CompoundTag().apply { put(modelEntryId.toString(), legacyEntry) })
            }

            Scene(SceneContext.SERVER).use { scene ->
                val root = scene.create("legacy_actor")
                SceneTreeData.apply(root, legacyTag, syncOnly = false)

                assertEquals(SceneSource(modelLoc), root.sceneSource)
                assertTrue(root.hasModelArmature())
                assertTrue(root.components.values.none { it is Model })

                // When a node already has its own SceneSource, a legacy Model migrates onto an authored child node.
                val secondaryTag = CompoundTag().apply {
                    putString("source", modelLoc)
                    put("components", CompoundTag().apply {
                        put(
                            UUID.randomUUID().toString(),
                            CompoundTag().apply {
                                putString("type", "hollowengine:model")
                                putBoolean("enabled", true)
                                put("data", NBTFormat.serialize(Model.serializer(), Model(id = "backup", model = modelLoc)))
                            },
                        )
                    })
                }
                SceneTreeData.apply(root, secondaryTag, syncOnly = false)
                assertEquals(SceneSource(modelLoc), root.sceneSource)
                val backup = assertNotNull(root.children.singleOrNull { it.name == "backup" })
                assertEquals(SceneSource(modelLoc), backup.sceneSource)
                assertTrue(backup.components.values.none { it is Model })
            }
        }
    }
}
