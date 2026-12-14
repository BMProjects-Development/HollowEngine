package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.ModelNodeSource
import ru.hollowhorizon.hollowengine.common.models.SceneModelIndex
import ru.hollowhorizon.hollowengine.common.models.clearModelSource
import ru.hollowhorizon.hollowengine.common.models.setModelSource
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SceneObjectMountTest {
    @AllowMultiple
    @SchemaType
    @Syncable
    private class SyncedTag(var label: String = "") : Component()

    private val namespace = "test_mount"
    private val prefabs = TestPrefabSource(namespace)
    private val types = TestComponentTypes()
    private val context = object : SceneContext { override val side = LogicalSide.SERVER }

    @BeforeTest
    fun setUp() {
        types.register("$namespace:synced".rl, SyncedTag::class)
        ScenePrefabs.register(prefabs)
    }

    @AfterTest
    fun tearDown() {
        ScenePrefabs.unregister(namespace)
        types.close()
    }

    @Test
    fun `SceneObject allocates mount defaults and model collaborators lazily and releases them when cleared`() {
        val baseId = "$namespace:lazy_prefab".rl
        val compId = UUID.randomUUID()
        prefabs.files[baseId] = ScenePrefab.of(
            ops = listOf(
                PrefabOp.AddNode(name = "Part"),
                PrefabOp.SetComponent(listOf("Part"), compId, checkNotNull(SceneComponentData.encode(SyncedTag("part"), true))),
            ),
        )

        Scene(context).use { scene ->
            val plain = scene.create("plain")
            assertNull(plain.sourceMount)
            assertNull(scene.extensionOrNull<SceneModelIndex>())

            // Model node is allocated only when setModelSource is called, and freed on clearModelSource.
            plain.setModelSource(object : ModelNodeSource {
                override val index = 0
                override val name = "plain"
                override val path = "plain"
                override val hasMesh = false
                override val skinJoints = emptyList<Int>()
                override val restTransform = TrsTransformF()
            })
            assertNotNull(scene.extensionOrNull<SceneModelIndex>()?.get(plain))
            plain.clearModelSource()
            assertNull(scene.extensionOrNull<SceneModelIndex>()?.get(plain))

            // Mount and defaults allocate only on mount roots / imported nodes, and clear on unpackSceneSource.
            plain.setSceneSource(SceneSource(baseId.toString()))
            assertNotNull(plain.sourceMount)
            val part = assertNotNull(plain.child("Part"))
            assertNull(part.sourceMount)

            plain.unpackSceneSource()
            assertNull(plain.sourceMount)
            assertNull(part.sourceMount)
            assertFalse(part.isImported)
        }
    }
}
