package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.coroutines.flow.MutableStateFlow
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.testModelFlowResolver
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.bytes
import ru.hollowhorizon.hollowengine.client.vfx.vfxEffects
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
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import ru.hollowhorizon.hollowengine.client.models.internal.Model as AssetModel

class PrefabEditorAndVfxRegressionTest {
    private val namespace = "test_prefab_vfx"
    private val prefabs = TestPrefabSource(namespace)
    private val types = TestComponentTypes()

    @BeforeTest
    fun setUp() {
        types.register(VfxEmitterSpec::class)
        types.register(ItemSlot::class)
        types.register("test:vfx_reg_mesh".rl, Mesh::class, synced = true)
        types.register(ModelArmature.TYPE_ID, ModelArmature::class, synced = true)
        ScenePrefabs.register(prefabs)
    }

    @AfterTest
    fun tearDown() {
        testModelFlowResolver = null
        ModelPrefabImporter.invalidate()
        ScenePrefabs.unregister(namespace)
        types.close()
    }

    private val modelLoc = "$namespace:models/hands.gltf"

    private class Hand(val name: String, rate: Float, duration: Float) {
        val path = listOf("Body", name)
        val id = UUID.randomUUID()
        val spec = VfxEmitterSpec(emission = VfxEmission(rate = VfxValue.Const(rate), duration = duration))
    }

    private val hands = listOf(Hand("RightHandItem", 10f, 2f), Hand("LeftHandItem", 25f, 4f))

    private fun handPrefab() = ScenePrefab.of(
        base = modelLoc,
        ops = hands.map { PrefabOp.SetComponent(it.path, it.id, encodeComponent(it.spec)) },
    )

    private fun handsModel() = buildModel(
        NodeDefinition(0, "Body", hands.mapIndexedTo(mutableListOf()) { index, hand ->
            NodeDefinition(index + 1, hand.name, mutableListOf(), TrsTransformF(), mesh = assetMesh("hand"))
        }, TrsTransformF()),
    )

    private fun pendingModel() = MutableStateFlow(AssetModel.EMPTY).also { flow ->
        testModelFlowResolver = { loc -> flow.takeIf { loc == modelLoc } }
    }

    private fun assertHandEffects(root: SceneObject) {
        for (hand in hands) {
            val node = assertNotNull(root.resolveRelative(hand.path))
            assertTrue(node.enabled)
            assertTrue(node.isVisible)
            val value = node.component(hand.id)
            assertEquals(hand.spec.emission, if (value is ComponentConfig) value[VfxEmitterSpec::emission] else (value as VfxEmitterSpec).emission)
        }
    }

    @Test
    fun `the editor reapplies both hand effects once when the model loads`() {
        val flow = pendingModel()
        val initial = handPrefab()
        HollowIdePrefabDocument(initial.bytes()).use { doc ->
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

            assertHandEffects(doc.root)
            val reparsed = ScenePrefab.read(doc.encode().inputStream())
            assertEquals(initial.base, reparsed.base)
            assertEquals(initial.ops, reparsed.ops)
        }
    }

    @Test
    fun `model-based prefab activates both hand VFX components on client async load and server spawn`() {
        val prefabId = "$namespace:dual_hands_vfx".rl
        prefabs.files[prefabId] = handPrefab()
        val model = handsModel()
        ModelPrefabImporter.setProvider(ModelAssetProvider { loc -> if (loc.toString() == modelLoc) model else null }).use {
            Scene(SceneContext.SERVER).use { serverScene ->
                val entityRoot = serverScene.create("entity")
                entityRoot.setSceneSource(SceneSource(prefabId.toString()))
                assertTrue(entityRoot.sourceReady)
                assertHandEffects(entityRoot)
            }
        }

        val flow = pendingModel()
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
            assertHandEffects(entityRoot)
        }
    }
}
