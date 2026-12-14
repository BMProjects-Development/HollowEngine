package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat

import kotlinx.coroutines.flow.MutableStateFlow
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.client.scene.ClientModelArmature
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.testModelFlowResolver
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.ModelArmature
import ru.hollowhorizon.hollowengine.common.models.ModelAssetProvider
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlin.reflect.KClass
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import ru.hollowhorizon.hollowengine.client.models.internal.Mesh as AssetMesh
import ru.hollowhorizon.hollowengine.client.models.internal.Model as AssetModel
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelScene

class SceneReloadAndCleanupTest {
    @SchemaType
    @Syncable
    private class ReloadNote(var text: String = "") : Component()

    @SchemaType
    private class RemovedAddonComp(var value: Int = 42) : Component()

    @SchemaType
    private class LateAddonComp(var value: Int = 99) : Component()

    private fun assertNote(expected: String, actual: Any?) {
        assertEquals(expected, (actual as? ReloadNote)?.text)
    }

    private val namespace = "test_reload_cleanup"
    private val stored = LinkedHashMap<ResourceLocation, ScenePrefab>()
    private val prefabSource = object : PrefabSource {
        override val namespace: String = this@SceneReloadAndCleanupTest.namespace
        override fun list(): List<ResourceLocation> = stored.keys.toList()
        override fun read(id: ResourceLocation): ScenePrefab? = stored[id]
    }
    private val registered = ArrayList<ResourceLocation>()

    @BeforeTest
    fun setUp() {
        LogicalSide.entries.forEach(SceneBindingsLifecycle::resetResourcesLoaded)
        registerIfMissing(ModelArmature.TYPE_ID, ModelArmature::class)
        registerIfMissing("test:reload_note".rl, ReloadNote::class)
        registerIfMissing("test:reload_mesh".rl, Mesh::class)
        ScenePrefabs.register(prefabSource)
    }

    @AfterTest
    fun tearDown() {
        testModelFlowResolver = null
        ModelPrefabImporter.invalidate()
        ScenePrefabs.unregister(namespace)
        stored.clear()
        registered.forEach(ComponentRegistry::unregister)
        registered.clear()
        LogicalSide.entries.forEach(SceneBindingsLifecycle::resetResourcesLoaded)
    }

    private fun <T : Component> registerIfMissing(id: ResourceLocation, type: KClass<T>) {
        if (ComponentRegistry.ofOrNull(id) == null && ComponentRegistry.ofOrNull(type) == null) {
            ComponentRegistry.register(id, type, synced = true)
            registered += id
        }
    }

    private fun assetMesh(materialName: String) = AssetMesh(
        listOf(Primitive(material = PbrMaterial().apply { name = materialName })),
        floatArrayOf(),
    )

    private fun buildModel(vararg roots: NodeDefinition): AssetModel =
        AssetModel(0, listOf(ModelScene(roots.toList())), emptySet())

    private fun encode(value: Any, enabled: Boolean = true): CompoundTag =
        checkNotNull(SceneComponentData.encode(value, enabled, syncOnly = false))

    @Test
    fun `reloadAll preserves matching SceneAddresses overrides user components authored children and user SceneSource`() {
        val baseId = "$namespace:reload_base".rl
        val turretId = "$namespace:nested_turret".rl
        val noteId = UUID.nameUUIDFromBytes("bone-note".toByteArray())

        stored[turretId] = ScenePrefab.of(
            ops = listOf(PrefabOp.AddNode(name = "Barrel")),
        )
        stored[baseId] = ScenePrefab.of(
            ops = listOf(
                PrefabOp.AddNode(name = "Torso"),
                PrefabOp.AddNode(parent = listOf("Torso"), name = "Arm_L"),
                PrefabOp.AddNode(parent = listOf("Torso"), name = "LegacyWing"),
            ),
        )

        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("actor")
            root.setSceneSource(SceneSource(baseId.toString()))

            val torso = assertNotNull(root.child("Torso"))
            val armL = assertNotNull(torso.child("Arm_L"))
            val legacyWing = assertNotNull(torso.child("LegacyWing"))

            armL.localTransform.set(TrsTransformF().translate(2f, 1f, 0f))
            armL.enabled = false
            armL.attach(ReloadNote("custom-arm"), noteId)
            val handAnchor = armL.create("HandAnchor")
            torso.setSceneSource(SceneSource(turretId.toString()))
            assertNotNull(torso.child("Barrel"))

            // Reload base prefab with a renamed sibling removing LegacyWing and adding Head.
            stored[baseId] = ScenePrefab.of(
                ops = listOf(
                    PrefabOp.AddNode(name = "Torso"),
                    PrefabOp.AddNode(parent = listOf("Torso"), name = "Arm_L"),
                    PrefabOp.AddNode(parent = listOf("Torso"), name = "Head"),
                ),
            )
            Scene.reloadAll(LogicalSide.SERVER)

            assertSame(torso, root.child("Torso"))
            assertSame(armL, torso.child("Arm_L"))
            assertSame(handAnchor, armL.children.first { !it.isImported })
            assertEquals(2f, armL.localTransform.translation.x)
            assertFalse(armL.enabled)
            assertNote("custom-arm", armL.component(noteId))
            assertNotNull(torso.child("Head"))
            assertNull(torso.child("LegacyWing"))
            assertTrue(legacyWing.isRemoved)
            assertEquals(SceneSource(turretId.toString()), torso.sceneSource)
            assertNotNull(torso.child("Barrel"))
        }
    }

    @Test
    fun `client armature source change across reload retains matching imported nodes and clears synthetic wrappers`() {
        val modelALoc = "$namespace:models/armature_a.glb".rl
        val modelBLoc = "$namespace:models/armature_b.glb".rl
        val prefabId = "$namespace:switching_prefab".rl

        val modelA = buildModel(
            NodeDefinition(
                0,
                null,
                mutableListOf(
                    NodeDefinition(1, "Body", mutableListOf(), TrsTransformF(), mesh = assetMesh("body_a")),
                ),
                TrsTransformF(),
            ).apply { isSynthetic = true },
        )
        val modelB = buildModel(
            NodeDefinition(
                0,
                "Body",
                mutableListOf(
                    NodeDefinition(1, "Helmet", mutableListOf(), TrsTransformF(), mesh = assetMesh("helm_b")),
                ),
                TrsTransformF(),
                mesh = assetMesh("body_b"),
            ),
        )

        val flows = mapOf(
            modelALoc.toString() to MutableStateFlow(modelA),
            modelBLoc.toString() to MutableStateFlow(modelB),
        )
        testModelFlowResolver = { flows[it] }
        stored[prefabId] = ScenePrefab.of(base = modelALoc.toString())

        ModelPrefabImporter.setProvider(
            LogicalSide.CLIENT,
            ModelAssetProvider { loc ->
                when (loc) {
                    modelALoc -> modelA
                    modelBLoc -> modelB
                    else -> null
                }
            },
        ).use {
            Scene(ClientSceneContext()).use { scene ->
                val root = scene.create("client_hero")
                root.setSceneSource(SceneSource(prefabId.toString()))

                val bodyBefore = assertNotNull(root.child("Body"))
                val customSocket = bodyBefore.create("WeaponSocket")

                stored[prefabId] = ScenePrefab.of(base = modelBLoc.toString())
                Scene.reloadAll(LogicalSide.CLIENT)

                val bodyAfter = assertNotNull(root.child("Body"))
                assertSame(bodyBefore, bodyAfter)
                assertSame(customSocket, bodyAfter.children.first { !it.isImported })
                assertEquals("Helmet", bodyAfter.child("Helmet")?.name)
                val armatureLifecycle = root.component(ModelArmature.COMPONENT_ID) as? ClientModelArmature
                assertNotNull(armatureLifecycle?.mount)
                assertEquals(modelBLoc, armatureLifecycle.mount?.location)
                assertEquals(modelB, armatureLifecycle.mount?.model)
            }
        }
    }

    @Test
    fun `reloadSceneSource with missing asset does not duplicate unresolved overrides in captured prefabs`() {
        val baseId = "$namespace:disappearing_base".rl
        stored[baseId] = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "Bone")))

        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("actor")
            root.setSceneSource(SceneSource(baseId.toString()))
            val bone = assertNotNull(root.child("Bone"))
            bone.enabled = false

            // Asset vanishes before reload: reloadSceneSource must not retain duplicate unresolvedOps.
            stored.remove(baseId)
            Scene.reloadAll(LogicalSide.SERVER)

            assertNull(root.unresolvedOps)
            val saved = ScenePrefab.branch(root)
            assertEquals(1, saved.ops.size)
        }
    }

    @Test
    fun `SceneBindingCleanup preserves before ready and in editors then rehydrates or prunes after resources load`() {
        val unknownTypeId = "$namespace:removed_addon_comp".rl
        ComponentRegistry.register(unknownTypeId, RemovedAddonComp::class, synced = false)
        val unknownTag = checkNotNull(SceneComponentData.encode(RemovedAddonComp(77), enabled = true, syncOnly = false))
        ComponentRegistry.unregister(unknownTypeId)

        val baseId = "$namespace:cleanup_base".rl
        val pendingModelLoc = "$namespace:models/pending_cleanup.glb".rl
        stored[baseId] = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "ValidBone")))

        val unknownCompId = UUID.randomUUID()
        val rehydratableCompId = UUID.randomUUID()
        val rehydratableTypeId = "$namespace:late_addon_comp".rl
        ComponentRegistry.register(rehydratableTypeId, LateAddonComp::class, synced = false)
        val lateTag = checkNotNull(SceneComponentData.encode(LateAddonComp(99), enabled = true, syncOnly = false))
        ComponentRegistry.unregister(rehydratableTypeId)

        val staleRemovedId = UUID.randomUUID()
        val snapshotWithInvalid = NBTFormat.serialize(ScenePrefab.serializer(), ScenePrefab.of(
            base = baseId.toString(),
            ops = listOf(
                PrefabOp.SetComponent(emptyList(), unknownCompId, unknownTag),
                PrefabOp.SetComponent(emptyList(), rehydratableCompId, lateTag),
                PrefabOp.SetEnabled(listOf("DeletedBone"), false),
                PrefabOp.RemoveComponent(emptyList(), staleRemovedId),
            ),
        )) as CompoundTag

        // Before resources load, cleanup is not auto-run by prefab restoration, and editor scenes keep unresolved data.
        Scene(ClientSceneContext(preserveUnresolvedBindings = true)).use { editorScene ->
            val editorRoot = editorScene.create("editor")
            PrefabOverrides.replace(editorRoot, ScenePrefab.readTag(snapshotWithInvalid))
            assertNotNull(editorRoot.component(unknownCompId))
            assertTrue(SceneComponentData.isUnknown(editorRoot.component(unknownCompId)!!))

            val editorReport = SceneBindingCleanup.cleanup(editorScene)
            assertTrue(editorReport.isEmpty)
            assertNotNull(editorRoot.component(unknownCompId))
        }

        // Register lateDescriptor before cleanupAll so rehydratableCompId recovers while unknownCompId is pruned.
        testModelFlowResolver = { loc ->
            if (loc == pendingModelLoc.toString()) MutableStateFlow(AssetModel.EMPTY) else null
        }

        Scene(ClientSceneContext()).use { liveScene ->
            val root = liveScene.create("live")
            PrefabOverrides.replace(root, ScenePrefab.readTag(snapshotWithInvalid))
            // Keep an orphan unresolved override + a pending model override + a missing addon prefab override.
            val orphan = root.create("orphan")
            orphan.unresolvedOps = listOf(
                PrefabOp.SetEnabled(listOf("MissingChild"), false),
            )
            val pendingNode = root.create("pending")
            pendingNode.setSceneSource(SceneSource(pendingModelLoc.toString()))
            assertFalse(pendingNode.sourceReady)
            pendingNode.unresolvedOps = listOf(
                PrefabOp.SetEnabled(listOf("AsyncBone"), false),
            )
            val missingAddonPrefabNode = root.create("missing_addon_prefab")
            missingAddonPrefabNode.setSceneSource(SceneSource("$namespace:unloaded_addon_prefab"))
            assertFalse(missingAddonPrefabNode.sourceReady)
            missingAddonPrefabNode.unresolvedOps = listOf(
                PrefabOp.SetEnabled(listOf("AddonBone"), false),
            )

            // Re-register late type, simulate SceneBindingsLifecycle + cleanupAll on reload.
            ComponentRegistry.register(rehydratableTypeId, LateAddonComp::class, synced = false)
            try {
                SceneBindingsLifecycle.markResourcesLoaded(LogicalSide.CLIENT)
                val report = SceneBindingCleanup.cleanupAll(LogicalSide.CLIENT, log = false)

                assertEquals(1, report.affectedScenes)
                assertEquals(mapOf(unknownTypeId.toString() to 1), report.preservedComponentTypes)
                assertEquals(mapOf(rehydratableTypeId.toString() to 1), report.rehydratedComponentTypes)
                assertEquals(mapOf("orphan -> MissingChild" to 1), report.droppedOverridePaths)
                assertEquals(1, report.droppedRemovedDefaults)

                // Missing component types and missing-prefab overrides are preserved intact rather than deleted.
                assertNotNull(root.component(unknownCompId))
                assertTrue(SceneComponentData.isUnknown(root.component(unknownCompId)!!))
                assertEquals(99, (root.component(rehydratableCompId) as? LateAddonComp)?.value)
                assertNull(orphan.unresolvedOps)
                assertNull(root.removedDefaults)
                assertNotNull(pendingNode.unresolvedOps)
                assertNotNull(missingAddonPrefabNode.unresolvedOps)

                // Saving and reloading without the addon preserves unknown component payloads and missing-prefab overrides.
                val resaved = ScenePrefab.branch(root)
                val reloaded = liveScene.create("reloaded_after_save")
                PrefabOverrides.replace(reloaded, resaved)
                assertNotNull(reloaded.component(unknownCompId))
                assertTrue(SceneComponentData.isUnknown(reloaded.component(unknownCompId)!!))

                // Once the missing addon returns, cleanup rehydrates the preserved component with its original data.
                ComponentRegistry.register(unknownTypeId, RemovedAddonComp::class, synced = false)
                try {
                    val reviveReport = SceneBindingCleanup.cleanupBranch(reloaded, log = false)
                    assertEquals(mapOf(unknownTypeId.toString() to 1), reviveReport.rehydratedComponentTypes)
                    assertEquals(77, (reloaded.component(unknownCompId) as? RemovedAddonComp)?.value)
                } finally {
                    ComponentRegistry.unregister(unknownTypeId)
                }
            } finally {
                ComponentRegistry.unregister(rehydratableTypeId)
            }

            // Once resources are loaded, applying entity NBT with missing addon components preserves them while pruning stale defaults.
            val lateSpawn = liveScene.create("late_spawn")
            PrefabOverrides.replace(lateSpawn, ScenePrefab.readTag(snapshotWithInvalid))
            assertNotNull(lateSpawn.component(unknownCompId))
            assertTrue(SceneComponentData.isUnknown(lateSpawn.component(unknownCompId)!!))
            assertNull(lateSpawn.removedDefaults)
        }
    }

    @Test
    fun `open HollowIdePrefabDocument without base reloads nested source on reloadAll`() {
        val mountedId = "$namespace:doc_nested_mount".rl
        stored[mountedId] = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "PartV1")))

        val bytes = ByteArrayOutputStream().also { out ->
            ScenePrefab.of(
                ops = listOf(PrefabOp.AddNode(name = "Socket", source = mountedId.toString())),
            ).write(out)
        }.toByteArray()

        HollowIdePrefabDocument(bytes).use { doc ->
            val socket = assertNotNull(doc.root.children.firstOrNull { it.name == "Socket" })
            assertNotNull(socket.child("PartV1"))

            stored[mountedId] = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "PartV2")))
            Scene.reloadAll(LogicalSide.CLIENT)

            assertNull(socket.child("PartV1"))
            assertNotNull(socket.child("PartV2"))
        }
    }

    @Test
    fun `targeted reload mounts nested source once and preserves enclosing overrides`() {
        val noteId = UUID.nameUUIDFromBytes("sword-overlay-note".toByteArray())
        var swordReads = 0
        val countingNs = "${namespace}_once"
        val countingSwordId = "$countingNs:sword".rl
        val countingHeroId = "$countingNs:hero".rl
        val countingStored = LinkedHashMap<ResourceLocation, ScenePrefab>().apply {
            put(
                countingSwordId,
                ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "Blade"))),
            )
            put(
                countingHeroId,
                ScenePrefab.of(
                    ops = listOf(
                        PrefabOp.AddNode(name = "HandSocket", source = countingSwordId.toString()),
                        PrefabOp.SetComponent(
                            listOf("HandSocket", "Blade"),
                            noteId,
                            encode(ReloadNote("enchanted-blade")),
                        ),
                        PrefabOp.AddNode(
                            parent = listOf("HandSocket", "Blade"),
                            name = "Gem",
                        ),
                    ),
                ),
            )
        }
        ScenePrefabs.register(
            object : PrefabSource {
                override val namespace: String = countingNs
                override fun list(): List<ResourceLocation> = countingStored.keys.toList()
                override fun read(id: ResourceLocation): ScenePrefab? {
                    if (id == countingSwordId) swordReads++
                    return countingStored[id]
                }
            },
        )

        try {
            Scene(SceneContext.SERVER).use { scene ->
                val root = scene.create("hero")
                root.setSceneSource(SceneSource(countingHeroId.toString()))

                // Evaluation and the nested mount share the same source definition.
                assertEquals(1, swordReads)
                val handSocket = assertNotNull(root.child("HandSocket"))
                val blade = assertNotNull(handSocket.child("Blade"))
                assertNote("enchanted-blade", blade.component(noteId))
                assertNotNull(blade.child("Gem"))

                // Now update ONLY countingSwordId (adding Guard) and reload only dependent sources of countingSwordId.
                swordReads = 0
                countingStored[countingSwordId] = ScenePrefab.of(
                    ops = listOf(
                        PrefabOp.AddNode(name = "Blade"),
                        PrefabOp.AddNode(name = "Guard"),
                    ),
                )
                Scene.reloadDependentSources(LogicalSide.SERVER, countingSwordId)

                assertEquals(1, swordReads)
                assertNotNull(handSocket.child("Guard"))
                assertSame(blade, handSocket.child("Blade"))
                assertNote("enchanted-blade", blade.component(noteId))
                assertNotNull(blade.child("Gem"))
            }
        } finally {
            ScenePrefabs.unregister(countingNs)
        }
    }

    @Test
    fun `immediate and deferred edits follow the authored child when its name collides with an import`() {
        val base = "$namespace:arms".rl
        stored[base] = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "Arm")))
        val path = listOf("Arm")
        val id = UUID.randomUUID()
        val pose = SceneTransformSerializer.writePose(TrsTransformF().translate(3f, 0f, 0f))
        val ops = listOf(
            PrefabOp.AddNode(name = "Arm"),
            PrefabOp.SetPose(path, pose),
            PrefabOp.SetEnabled(path, false),
            PrefabOp.SetComponent(path, id, encode(ReloadNote("custom"))),
            PrefabOp.AddNode(path, "Hand"),
        )
        Scene(SceneContext.SERVER).use { scene ->
            val editor = scene.create("editor")
            assertTrue(PrefabOpApplier.mountForEditing(editor, ScenePrefab.of(base.toString(), ops)).isEmpty())
            val deferred = scene.create("deferred")
            deferred.setSceneSource(SceneSource(base.toString()))
            deferred.unresolvedOps = ops
            assertTrue(PrefabOverrides.applyDeferredOverrides(deferred, syncOnly = false).isEmpty())
            for (root in listOf(editor, deferred)) {
                val imported = assertNotNull(root.child("Arm"))
                assertTrue(imported.enabled)
                assertTrue(imported.children.isEmpty())
                assertNull(imported.component(id))
                val authored = assertNotNull(root.child("Arm (2)"))
                assertFalse(authored.enabled)
                assertEquals(3f, authored.localTransform.translation.x)
                assertNote("custom", authored.component(id))
                assertNotNull(authored.child("Hand"))
            }
        }
    }

    @Test
    fun `later operations cancel queued activation and component writes before commit`() {
        val path = listOf("arm")
        val id = UUID.randomUUID()
        val prefab = ScenePrefab.of(ops = listOf(
            PrefabOp.AddNode(name = "arm", enabled = false),
            PrefabOp.SetEnabled(path, true),
            PrefabOp.SetComponent(path, id, encode(ReloadNote("queued"))),
            PrefabOp.SetEnabled(path, false),
            PrefabOp.RemoveComponent(path, id),
        ))
        Scene(SceneContext.SERVER).use { scene ->
            val owner = scene.create("actor")
            prefab.applyTo(owner)
            val arm = assertNotNull(owner.child("arm"))
            assertFalse(arm.enabled)
            assertNull(arm.component(id))
        }
    }

    @Test
    fun `exception during deferred override application preserves unprocessed unresolvedOps`() {
        val baseId = "$namespace:failing_override_base".rl
        val noteId = UUID.nameUUIDFromBytes("failing-override-note".toByteArray())
        stored[baseId] = ScenePrefab.of(
            ops = listOf(
                PrefabOp.AddNode(name = "First"),
                PrefabOp.AddNode(name = "Second"),
                PrefabOp.AddNode(name = "Third"),
            ),
        )

        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("actor")
            root.setSceneSource(SceneSource(baseId.toString()))
            val first = assertNotNull(root.child("First"))
            val second = assertNotNull(root.child("Second"))
            val third = assertNotNull(root.child("Third"))

            var shouldThrowOnSecond = true
            second.observe(object : SceneObjectObserver {
                override fun onActivityChanged(active: Boolean) {
                    if (shouldThrowOnSecond && !active) error("Simulated failure on Second")
                }
            })

            root.unresolvedOps = listOf(
                PrefabOp.SetComponent(listOf("First"), noteId, encode(ReloadNote("one"))),
                PrefabOp.SetEnabled(listOf("Second"), false),
                PrefabOp.SetComponent(listOf("Second"), noteId, encode(ReloadNote("two"))),
                PrefabOp.SetComponent(listOf("Third"), noteId, encode(ReloadNote("three"))),
            )

            assertFailsWith<IllegalStateException> {
                PrefabOverrides.applyDeferredOverrides(root, syncOnly = false)
            }

            // First was applied and removed from pending; Second and Third must still be preserved.
            assertNote("one", first.component(noteId))
            val remaining = assertNotNull(root.unresolvedOps)
            assertEquals(3, remaining.size)
            assertNull(third.component(noteId))

            // Clearing the failure allows retrying cleanup / applyDeferredOverrides to apply Second & Third cleanly.
            shouldThrowOnSecond = false
            PrefabOverrides.applyDeferredOverrides(root, syncOnly = false)
            assertNull(root.unresolvedOps)
            assertFalse(second.enabled)
            assertNote("two", second.component(noteId))
            assertNote("three", third.component(noteId))
        }
    }
}
