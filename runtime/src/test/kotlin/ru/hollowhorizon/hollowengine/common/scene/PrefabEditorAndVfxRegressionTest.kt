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
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.client.vfx.vfxEffects
import ru.hollowhorizon.hollowengine.common.attachments.components.Model
import ru.hollowhorizon.hollowengine.common.models.ItemSlot
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.ModelArmature
import ru.hollowhorizon.hollowengine.common.models.ModelAssetProvider
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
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
    private val types = listOf(
        "test:vfx_reg_mesh".rl to Mesh::class,
        ModelArmature.TYPE_ID to ModelArmature::class,
    )
    private val registered = ArrayList<ResourceLocation>()
    private val annotatedHandles = ArrayList<ExtensionHandle>()

    @BeforeTest
    fun setUp() {
        for (type in listOf(VfxEmitterSpec::class.java, ItemSlot::class.java)) {
            if (ComponentRegistry.ofOrNull(type.kotlin) == null) {
                annotatedHandles += ComponentRegistry.registerAnnotated(type)
            }
        }
        for ((id, type) in types) {
            if (ComponentRegistry.ofOrNull(id) == null && ComponentRegistry.ofOrNull(type) == null) {
                ComponentRegistry.register(id, type, synced = true)
                registered += id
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
        registered.forEach(ComponentRegistry::unregister)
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
        val rightPath = listOf("Body", "RightHandItem")
        val leftPath = listOf("Body", "LeftHandItem")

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
            assertEquals(rightSpec.emission, (rightNode.component(rightId) as VfxEmitterSpec).emission)
            assertEquals(leftSpec.emission, (leftNode.component(leftId) as VfxEmitterSpec).emission)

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
        val rightPath = listOf("Body", "RightHandItem")
        val leftPath = listOf("Body", "LeftHandItem")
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
                    rightSpec.emission,
                    (entityRoot.resolveRelative(rightPath)?.component(rightId) as VfxEmitterSpec).emission,
                )
                assertEquals(
                    leftSpec.emission,
                    (entityRoot.resolveRelative(leftPath)?.component(leftId) as VfxEmitterSpec).emission,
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
            assertEquals(rightSpec.emission, (rightNode.component(rightId) as VfxEmitterSpec).emission)
            assertEquals(leftSpec.emission, (leftNode.component(leftId) as VfxEmitterSpec).emission)
        }
    }

    @Test
    fun `ScenePrefab write omits null base`() {
        val emptyBytes = writeSnbt(ScenePrefab.empty())
        val tag = TagParser.parseTag(emptyBytes.decodeToString())
        assertFalse(tag.contains("base"))
        assertFalse(tag.contains("mounts"))
        val decoded = ScenePrefab.read(emptyBytes.inputStream())
        assertNull(decoded.base)
        assertTrue(decoded.ops.isEmpty())
    }
}
