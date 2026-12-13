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
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SceneTreeUnifiedAndObjectTest {
    @AllowMultiple
    @SchemaType
    @Syncable
    private class SyncedTag(var label: String = "") : Component()

    @SchemaType
    private class ServerTag(var secret: String = "") : Component()

    private fun assertSynced(expected: String, actual: Any?) {
        assertEquals(expected, (actual as? SyncedTag)?.label)
    }

    private fun assertServer(expected: String, actual: Any?) {
        assertEquals(expected, (actual as? ServerTag)?.secret)
    }

    private val namespace = "test_unified_tree"
    private val stored = LinkedHashMap<ResourceLocation, ScenePrefab>()
    private val prefabSource = object : PrefabSource {
        override val namespace = this@SceneTreeUnifiedAndObjectTest.namespace
        override fun list() = stored.keys.toList()
        override fun read(id: ResourceLocation): ScenePrefab? = stored[id]
    }
    private val context = object : SceneContext { override val side = LogicalSide.SERVER }
    private val syncedType = "$namespace:synced".rl
    private val serverType = "$namespace:server_only".rl

    @BeforeTest
    fun setup() {
        ComponentRegistry.register(syncedType, SyncedTag::class)
        ComponentRegistry.register(serverType, ServerTag::class)
        ScenePrefabs.register(prefabSource)
    }

    @AfterTest
    fun teardown() {
        ScenePrefabs.unregister(namespace)
        stored.clear()
        ComponentRegistry.unregister(syncedType)
        ComponentRegistry.unregister(serverType)
    }

    @Test
    fun `world instance round-trips in unified base plus ops format and reconciles syncOnly safely`() {
        val defaultCompId = UUID.randomUUID()
        val extraCompId = UUID.randomUUID()
        val serverOnlyId = UUID.randomUUID()
        val removedCompId = UUID.randomUUID()
        val subId = "$namespace:sub_rig".rl
        val rootId = "$namespace:root_rig".rl

        stored[subId] = ScenePrefab.of(
            ops = listOf(
                PrefabOp.AddNode(name = "Tip"),
            ),
        )
        stored[rootId] = ScenePrefab.of(
            ops = listOf(
                PrefabOp.AddNode(name = "Mount"),
                PrefabOp.SetComponent(listOf("Mount"), defaultCompId, checkNotNull(SceneComponentData.encode(SyncedTag("default"), true))),
                PrefabOp.SetComponent(listOf("Mount"), removedCompId, checkNotNull(SceneComponentData.encode(SyncedTag("removable"), true))),
            ),
        )

        val savedDiskTag = Scene(context).use { serverScene ->
            val root = serverScene.create("entity")
            root.setSceneSource(SceneSource(rootId.toString()))
            val mount = assertNotNull(root.child("Mount"))
            mount.localTransform.set(TrsTransformF().apply { translation.set(Vec3f(1f, 2f, 3f)) })
            mount.enabled = false
            mount.detach(removedCompId)

            val attached = mount.create("Extra")
            attached.attach(SyncedTag("hello"), extraCompId)
            attached.attach(ServerTag("private"), serverOnlyId)
            attached.setSceneSource(SceneSource(subId.toString()))
            val tip = assertNotNull(attached.child("Tip"))
            tip.enabled = false

            val disk = SceneTreeData.write(root, syncOnly = false)
            assertEquals(rootId.toString(), disk.getString("base"))
            assertTrue(disk.contains("ops"))
            assertFalse(disk.contains("components"))
            assertFalse(disk.contains("children"))
            assertFalse(disk.contains("overrides"))
            assertFalse(disk.contains("removedComponents"))
            assertFalse(disk.contains("source"))
            disk
        }

        // Load full state on a replica server scene
        Scene(context).use { serverReplicaScene ->
            val serverReplica = serverReplicaScene.create("replica")
            serverReplica.attach(ServerTag("keep_me_until_sync_check"), serverOnlyId)
            SceneTreeData.apply(serverReplica, savedDiskTag, syncOnly = false)

            assertEquals(SceneSource(rootId.toString()), serverReplica.sceneSource)
            val mount = assertNotNull(serverReplica.child("Mount"))
            assertEquals(1f, mount.localTransform.translation.x)
            assertFalse(mount.enabled)
            assertSynced("default", mount.component(defaultCompId))
            assertNull(mount.component(removedCompId))

            val attached = assertNotNull(mount.children.singleOrNull { it.name == "Extra" })
            assertSynced("hello", attached.component(extraCompId))
            assertServer("private", attached.component(serverOnlyId))
            assertEquals(SceneSource(subId.toString()), attached.sceneSource)
            val tip = assertNotNull(attached.child("Tip"))
            assertFalse(tip.enabled)

            // Sync-only reconciliation in an independent scene updates synced state while preserving server-only components
            Scene(context).use { clientScene ->
                val clientTarget = clientScene.create("client_target")
                clientTarget.attach(ServerTag("server_local"), serverOnlyId)
                val syncTag = SceneTreeData.writeNode(serverReplica, syncOnly = true)
                SceneTreeData.apply(clientTarget, syncTag, syncOnly = true)

                assertServer("server_local", clientTarget.component(serverOnlyId))
                val syncedMount = assertNotNull(clientTarget.child("Mount"))
                val syncedExtra = assertNotNull(syncedMount.children.singleOrNull { it.name == "Extra" })
                assertSynced("hello", syncedExtra.component(extraCompId))
                assertNull(syncedExtra.component(serverOnlyId)) // Filtered from sync payload, added to client_target not leaked

                // Applying updated snapshot in place reuses surviving nodes and restores defaults cleanly
                mount.attach(SyncedTag("removable"), removedCompId)
                val updatedSync = SceneTreeData.writeNode(serverReplica, syncOnly = true)
                SceneTreeData.apply(clientTarget, updatedSync, syncOnly = true)
                assertSame(syncedExtra, syncedMount.children.singleOrNull { it.name == "Extra" })
                assertSynced("removable", syncedMount.component(removedCompId))
            }
        }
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
