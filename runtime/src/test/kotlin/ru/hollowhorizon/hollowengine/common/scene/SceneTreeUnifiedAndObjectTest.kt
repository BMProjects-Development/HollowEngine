package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.Serializable
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.StringTag
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentSyncPolicy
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
    @Serializable
    private data class SyncedTag(val label: String)

    @Serializable
    private data class ServerTag(val secret: String)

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
        ComponentDescriptorRegistry.register(
            ComponentDescriptor(syncedType, SyncedTag::class, SyncedTag.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
        )
        ComponentDescriptorRegistry.register(
            ComponentDescriptor(serverType, ServerTag::class, ServerTag.serializer(), syncPolicy = ComponentSyncPolicy.NONE),
        )
        ScenePrefabs.register(prefabSource)
    }

    @AfterTest
    fun teardown() {
        ScenePrefabs.unregister(namespace)
        stored.clear()
        ComponentDescriptorRegistry.unregisterDescriptor(syncedType)
        ComponentDescriptorRegistry.unregisterDescriptor(serverType)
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
                PrefabOp.SetComponent(listOf(ScenePathSegment("Mount")), defaultCompId, checkNotNull(SceneComponentData.encode(SyncedTag("default"), true))),
                PrefabOp.SetComponent(listOf(ScenePathSegment("Mount")), removedCompId, checkNotNull(SceneComponentData.encode(SyncedTag("removable"), true))),
            ),
        )

        val savedDiskTag = Scene(context).use { serverScene ->
            val root = serverScene.create("entity")
            root.setSceneSource(SceneSource(rootId.toString()))
            val mount = assertNotNull(root.importedChild(ScenePathSegment("Mount")))
            mount.persistedTransform.set(TrsTransformF().apply { translation.set(Vec3f(1f, 2f, 3f)) })
            mount.persistedEnabled = false
            mount.detach(removedCompId)

            val attached = mount.create("Extra")
            attached.attach(SyncedTag("hello"), extraCompId)
            attached.attach(ServerTag("private"), serverOnlyId)
            attached.setSceneSource(SceneSource(subId.toString()))
            val tip = assertNotNull(attached.importedChild(ScenePathSegment("Tip")))
            tip.persistedEnabled = false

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
            val mount = assertNotNull(serverReplica.importedChild(ScenePathSegment("Mount")))
            assertEquals(1f, mount.localTransform.translation.x)
            assertFalse(mount.enabled)
            assertEquals(SyncedTag("default"), mount.component(defaultCompId))
            assertNull(mount.component(removedCompId))

            val attached = assertNotNull(mount.children.singleOrNull { it.name == "Extra" })
            assertEquals(SyncedTag("hello"), attached.component(extraCompId))
            assertEquals(ServerTag("private"), attached.component(serverOnlyId))
            assertEquals(SceneSource(subId.toString()), attached.sceneSource)
            val tip = assertNotNull(attached.importedChild(ScenePathSegment("Tip")))
            assertFalse(tip.enabled)

            // Sync-only reconciliation in an independent scene updates synced state while preserving server-only components
            Scene(context).use { clientScene ->
                val clientTarget = clientScene.create("client_target")
                clientTarget.attach(ServerTag("server_local"), serverOnlyId)
                val syncTag = SceneTreeData.writeNode(serverReplica, syncOnly = true)
                SceneTreeData.apply(clientTarget, syncTag, syncOnly = true)

                assertEquals(ServerTag("server_local"), clientTarget.component(serverOnlyId))
                val syncedMount = assertNotNull(clientTarget.importedChild(ScenePathSegment("Mount")))
                val syncedExtra = assertNotNull(syncedMount.children.singleOrNull { it.name == "Extra" })
                assertEquals(SyncedTag("hello"), syncedExtra.component(extraCompId))
                assertNull(syncedExtra.component(serverOnlyId)) // Filtered from sync payload, added to client_target not leaked

                // Applying updated snapshot in place reuses surviving nodes and restores defaults cleanly
                mount.attach(SyncedTag("removable"), removedCompId)
                val updatedSync = SceneTreeData.writeNode(serverReplica, syncOnly = true)
                SceneTreeData.apply(clientTarget, updatedSync, syncOnly = true)
                assertSame(syncedExtra, syncedMount.children.singleOrNull { it.name == "Extra" })
                assertEquals(SyncedTag("removable"), syncedMount.component(removedCompId))
            }
        }
    }

    @Test
    fun `legacy tree NBT loads one-way via LegacySceneTreeMigration and re-saves as base plus ops`() {
        val prefabId = "$namespace:legacy_base".rl
        val boneCompId = UUID.randomUUID()
        val removedId = UUID.randomUUID()
        val childId = UUID.randomUUID()
        val childCompId = UUID.randomUUID()
        stored[prefabId] = ScenePrefab.of(
            ops = listOf(
                PrefabOp.AddNode(name = "Arm"),
                PrefabOp.SetComponent(listOf(ScenePathSegment("Arm")), removedId, checkNotNull(SceneComponentData.encode(SyncedTag("base"), true))),
            ),
        )

        val legacyTree = CompoundTag().apply {
            putString("name", "legacy_root")
            putString("source", prefabId.toString())
            put("components", CompoundTag().apply {
                put(childCompId.toString(), checkNotNull(SceneComponentData.encode(SyncedTag("root_comp"), true)))
            })
            put("children", ListTag().apply {
                add(CompoundTag().apply {
                    putUUID("id", childId)
                    putString("name", "LegacyChild")
                    putBoolean("enabled", false)
                    put("components", CompoundTag())
                })
            })
            put("overrides", ListTag().apply {
                add(CompoundTag().apply {
                    put("path", ListTag().apply {
                        add(CompoundTag().apply {
                            putString("name", "Arm")
                            putInt("occurrence", 1)
                        })
                    })
                    put("components", CompoundTag().apply {
                        put(boneCompId.toString(), checkNotNull(SceneComponentData.encode(SyncedTag("arm_comp"), true)))
                    })
                    put("removedComponents", ListTag().apply {
                        add(StringTag.valueOf(removedId.toString()))
                    })
                })
            })
        }

        Scene(context).use { scene ->
            val root = scene.create("root")
            SceneTreeData.apply(root, legacyTree, syncOnly = false)

            assertEquals("legacy_root", root.name)
            assertEquals(SyncedTag("root_comp"), root.component(childCompId))
            val child = assertNotNull(scene.resolve(SceneAddress(childId)))
            assertEquals("LegacyChild", child.name)
            assertFalse(child.enabled)
            val arm = assertNotNull(root.importedChild(ScenePathSegment("Arm")))
            assertEquals(SyncedTag("arm_comp"), arm.component(boneCompId))
            assertNull(arm.component(removedId))

            val resaved = SceneTreeData.writeNode(root, syncOnly = false)
            assertFalse(resaved.contains("source"))
            assertFalse(resaved.contains("components"))
            assertFalse(resaved.contains("children"))
            assertFalse(resaved.contains("overrides"))
            assertFalse(resaved.contains("removedComponents"))
            assertEquals(prefabId.toString(), resaved.getString("base"))
            assertTrue(resaved.contains("ops"))
        }
    }

    @Test
    fun `SceneObject allocates mount defaults and model collaborators lazily and releases them when cleared`() {
        val baseId = "$namespace:lazy_prefab".rl
        val compId = UUID.randomUUID()
        stored[baseId] = ScenePrefab.of(
            ops = listOf(
                PrefabOp.AddNode(name = "Part"),
                PrefabOp.SetComponent(listOf(ScenePathSegment("Part")), compId, checkNotNull(SceneComponentData.encode(SyncedTag("part"), true))),
            ),
        )

        Scene(context).use { scene ->
            val plain = scene.create("plain")
            assertNull(plain.sourceMount)
            assertNull(scene.extensionOrNull<SceneNodeBaselines>())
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
            val part = assertNotNull(plain.importedChild(ScenePathSegment("Part")))
            assertNotNull(scene.extensionOrNull<SceneNodeBaselines>()?.get(part))
            assertNull(part.sourceMount)

            plain.unpackSceneSource()
            assertNull(plain.sourceMount)
            assertNull(scene.extensionOrNull<SceneNodeBaselines>()?.get(plain))
            assertNull(scene.extensionOrNull<SceneNodeBaselines>()?.get(part))
            assertNull(part.sourceMount)
            assertNotNull(part.createdId)
        }
    }
}
