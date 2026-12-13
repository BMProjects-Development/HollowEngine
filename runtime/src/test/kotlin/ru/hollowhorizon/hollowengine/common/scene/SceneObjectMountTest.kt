package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.resources.ResourceLocation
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
    private val stored = LinkedHashMap<ResourceLocation, ScenePrefab>()
    private val prefabSource = object : PrefabSource {
        override val namespace = this@SceneObjectMountTest.namespace
        override fun list() = stored.keys.toList()
        override fun read(id: ResourceLocation): ScenePrefab? = stored[id]
    }
    private val context = object : SceneContext { override val side = LogicalSide.SERVER }
    private val syncedType = "$namespace:synced".rl

    @BeforeTest
    fun setup() {
        ComponentRegistry.register(syncedType, SyncedTag::class)
        ScenePrefabs.register(prefabSource)
    }

    @AfterTest
    fun teardown() {
        ScenePrefabs.unregister(namespace)
        stored.clear()
        ComponentRegistry.unregister(syncedType)
    }

    @Test
    fun `SceneObject allocates mount defaults and model collaborators lazily and releases them when cleared`() {
        val baseId = "$namespace:lazy_prefab".rl
        val compId = UUID.randomUUID()
        stored[baseId] = ScenePrefab.of(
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
