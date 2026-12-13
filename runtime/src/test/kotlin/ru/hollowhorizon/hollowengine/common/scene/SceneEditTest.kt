package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.Transient
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.ModelSceneInstance
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.Model as AssetModel
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelAssetScene
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.bytes
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldSceneUndo
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.ModelNodeSource
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.models.setModelSource
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.UUID
import kotlin.test.*

class SceneEditTest {
    @SchemaType
    @Syncable
    private class Visible(var value: Int = 0) : Component()

    @SchemaType
    private class ServerOnly(var value: Int = 0) : Component()

    private fun assertVisible(expected: Int, actual: Any?) {
        assertEquals(expected, (actual as? Visible)?.value)
    }

    private fun assertServerOnly(expected: Int, actual: Any?) {
        assertEquals(expected, (actual as? ServerOnly)?.value)
    }

    private val namespace = "test_scene_edit"
    private val stored = LinkedHashMap<ResourceLocation, ScenePrefab>()
    private val prefabSource = object : PrefabSource {
        override val namespace = this@SceneEditTest.namespace
        override fun list() = stored.keys.toList()
        override fun read(id: ResourceLocation): ScenePrefab? = stored[id]
    }
    private val context = object : SceneContext { override val side = LogicalSide.SERVER }
    private val visibleType = "test:edit_visible".rl
    private val privateType = "test:edit_private".rl

    @BeforeTest
    fun register() {
        ComponentRegistry.register(visibleType, Visible::class)
        ComponentRegistry.register(privateType, ServerOnly::class)
        ScenePrefabs.register(prefabSource)
    }

    @AfterTest
    fun unregister() {
        ScenePrefabs.unregister(namespace)
        stored.clear()
        ComponentRegistry.unregister(visibleType)
        ComponentRegistry.unregister(privateType)
    }

    @Test
    fun `model overrides wait for the asset and keep private components server side`() {
        val prefabId = "$namespace:body".rl
        val loadedPrefab = ScenePrefab.of(
            ops = listOf(
                PrefabOp.AddNode(name = "hand"),
                PrefabOp.AddNode(name = "hand#2"),
            ),
        )
        stored[prefabId] = loadedPrefab

        Scene(context).use { server ->
            val root = server.create("root")
            val mount = root.create("geometry")
            mount.setSceneSource(SceneSource(prefabId.toString()))
            val hand = mount.child("hand#2")!!
            val audioId = UUID.randomUUID()
            val privateId = hand.attach(ServerOnly(37))
            val add = SceneEdit.Component(hand.address, audioId, null, SceneComponentData.encode(Visible(5), true))
            assertTrue(add.applyTo(root, syncOnly = true))
            val saved = SceneTreeData.writeNode(root, syncOnly = false)

            stored.remove(prefabId)
            ScenePrefabs.invalidate(context.side, prefabId)
            Scene(context).use { loading ->
                val local = loading.create("root")
                SceneTreeData.apply(local, saved, syncOnly = false)
                assertNull(loading.resolve(hand.address))
                val synced = SceneTreeData.writeNode(local, syncOnly = true)
                Scene(context).use { remote ->
                    val replica = remote.create("root")
                    SceneTreeData.apply(replica, synced, syncOnly = true)
                    stored[prefabId] = loadedPrefab
                    replica.children.single().reloadSceneSource()
                    val first = replica.children.single().child("hand")!!
                    val second = replica.children.single().child("hand#2")!!
                    assertTrue(first.components.isEmpty())
                    assertEquals(hand.address, second.address)
                    assertVisible(5, second.component(audioId))
                    assertNull(second.component(privateId))
                }
                stored[prefabId] = loadedPrefab
                local.children.single().reloadSceneSource()
                val restored = local.children.single().child("hand#2")!!
                assertServerOnly(37, restored.component(privateId))
            }
        }
    }

    @Test
    fun `moving a tracked branch onto a loaded bone updates its path and preserves components`() {
        val prefabId = "$namespace:body_move".rl
        stored[prefabId] = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "hand")))
        Scene(context).use { server ->
            Scene(context).use { client ->
                val root = server.create("root")
                val mount = root.create("geometry")
                mount.setSceneSource(SceneSource(prefabId.toString()))
                val hand = mount.child("hand")!!
                val effect = root.create("effect")
                val binding = effect.attach(Visible(5))
                val replica = client.create("root")
                SceneTreeData.apply(replica, SceneTreeData.writeNode(root, syncOnly = true), syncOnly = true)
                val replicaMount = replica.children.first { it.name == "geometry" }
                val replicaHand = replicaMount.child("hand")!!
                assertNotNull(client.resolve(effect.address))
                assertTrue(SceneEdit.Move(effect.address, root.address, hand.address).applyTo(root, syncOnly = true))
                SceneTreeData.apply(replica, SceneTreeData.writeNode(root, syncOnly = true), syncOnly = true)
                val moved = checkNotNull(client.resolve(effect.address))
                assertSame(replicaHand, moved.parent)
                assertVisible(5, moved.component(binding))
            }
        }
    }

    @Test
    fun `cloned SceneSource mounts keep independent branches and applying a prefab again preserves other edits`() {
        val prefabId = "$namespace:body_clone".rl
        stored[prefabId] = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "hand")))
        Scene(context).use { scene ->
            val original = scene.create("original")
            val source = original.create("geometry")
            source.setSceneSource(SceneSource(prefabId.toString()))
            val originalHand = source.child("hand")!!
            val effect = originalHand.create("effect")
            val binding = effect.attach(Visible(5))
            val prefab = ScenePrefab.capture(original)

            val first = scene.create("first")
            prefab.applyTo(first)
            val firstHand = first.children.single().child("hand")!!
            val firstEffect = firstHand.children.single()
            val second = scene.create("second")
            prefab.applyTo(second)
            val secondHand = second.children.single().child("hand")!!
            val secondEffect = secondHand.children.single()

            assertNotEquals(effect.address, firstEffect.address)
            assertNotEquals(firstEffect.address, secondEffect.address)
            assertVisible(5, secondEffect.component(binding))
            firstEffect.setComponent(binding, Visible(9))
            assertVisible(5, secondEffect.component(binding))

            val sound = firstHand.create("sound")
            prefab.applyTo(first)
            assertEquals(listOf(firstEffect, sound), firstHand.children)
            assertVisible(5, firstEffect.component(binding))
        }
    }

    @Test
    fun `serialized undo checks the changed binding and leaves independent edits alone`() {
        Scene(context).use { scene ->
            val root = scene.create("root")
            val node = root.create("box")
            val other = root.create("other")
            val id = node.attach(Visible(1))
            val before = node.editComponentData(id, syncOnly = true)
            val after = SceneComponentData.encode(Visible(2), enabled = true)
            val edit = SceneEdit.Component(node.address, id, before, after)
            val received = NBTFormat.deserialize(SceneEdit.serializer(), NBTFormat.serialize(SceneEdit.serializer(), edit))
            assertTrue(received.applyTo(root, syncOnly = true))
            other.rename("shelf")
            assertTrue(received.inverse().applyTo(root, syncOnly = true))
            assertEquals("shelf", other.name)
            assertVisible(1, node.component(id))
            assertTrue(received.applyTo(root, syncOnly = true))
            node.setComponent(id, Visible(3))
            assertFalse(received.inverse().applyTo(root, syncOnly = true))
            assertVisible(3, node.component(id))
            node.remove()
            assertFalse(received.applyTo(root, syncOnly = true))
        }
    }

    @Test
    fun `a server undo restores private data and branch structure`() {
        Scene(context).use { scene ->
            val root = scene.create("root")
            val branch = root.create("branch")
            val child = branch.create("child")
            val childAddress = child.address
            val privateBinding = child.attach(ServerOnly(42))
            val branchAddress = branch.address
            val token = UUID.randomUUID()
            val entity = UUID.randomUUID()
            val before = branch.editBranchData(syncOnly = true)
            val edit = SceneEdit.Branch(root.address, branch.name, before, null)
            val history = WorldSceneUndo()

            child.attach(Visible(1))
            assertFalse(history.applyBranch(entity, root, edit, token, restore = false))
            assertFalse(branch.isRemoved)
            val accepted = edit.copy(before = branch.editBranchData(syncOnly = true))
            child.setComponent(privateBinding, ServerOnly(43))
            assertTrue(history.applyBranch(entity, root, accepted, token, restore = false))
            assertNull(scene.resolve(branchAddress))
            assertFalse(history.applyBranch(UUID.randomUUID(), root, accepted.inverse(), token, restore = true))
            assertTrue(history.applyBranch(entity, root, accepted.inverse(), token, restore = true))
            assertServerOnly(43, scene.resolve(childAddress)?.component(privateBinding))
            assertFalse(history.applyBranch(entity, root, accepted.inverse(), token, restore = true))
        }
    }

    @Test
    fun `applying a tracked reparent preserves the node and its local state`() {
        Scene(context).use { server ->
            Scene(context).use { client ->
                val root = server.create("root")
                val replica = client.create("root")
                val destination = root.create("destination")
                val source = root.create("source")
                val node = source.create("child")
                val id = node.attach(Visible(5))
                SceneTreeData.apply(replica, SceneTreeData.writeNode(root, syncOnly = true), syncOnly = true)
                assertNotNull(client.resolve(node.address))
                val move = SceneEdit.Move(node.address, source.address, destination.address)
                assertTrue(move.applyTo(root, syncOnly = true))
                SceneTreeData.apply(replica, SceneTreeData.writeNode(root, syncOnly = true), syncOnly = true)
                val remoteChild = checkNotNull(client.resolve(node.address))
                assertEquals(destination.address, remoteChild.parent?.address)
                assertVisible(5, remoteChild.component(id))
            }
        }
    }

    @Test
    fun `a snapshot reconciles swapped names and moves out of removed parents`() {
        Scene(context).use { server ->
            Scene(context).use { client ->
                val root = server.create("root")
                val first = root.create("first")
                val second = root.create("second")
                root.create("unchanged")
                val obsolete = root.create("obsolete")
                val moved = obsolete.create("moved")
                val removed = moved.create("removed")
                val removedAddress = removed.address
                val replica = client.create("root")
                SceneTreeData.apply(replica, SceneTreeData.writeNode(root, syncOnly = true), syncOnly = true)
                first.rename("temporary")
                second.rename("first")
                first.rename("second")
                moved.reparent(first)
                removed.remove()
                obsolete.remove()

                SceneTreeData.apply(replica, SceneTreeData.writeNode(root, syncOnly = true), syncOnly = true)

                val remoteSecond = checkNotNull(replica.child("second"))
                assertNotNull(replica.child("first"))
                assertSame(remoteSecond, remoteSecond.child("moved")?.parent)
                assertNull(client.resolve(removedAddress))
                assertEquals(root.children.map { it.name }.toSet(), replica.children.map { it.name }.toSet())
            }
        }
    }

    @Test
    fun `imported overrides target unique sibling names and clearing restores defaults`() {
        Scene(context).use { server ->
            Scene(context).use { client ->
                val root = server.create("root")
                root.importChild("joint")
                val joint = root.importChild("joint#2")
                val component = joint.attach(Visible(1))
                joint.enabled = false
                joint.localTransform.set(TrsTransformF().translate(2f, 1f, 0f))
                val replica = client.create("root")
                val first = replica.importChild("joint")
                val second = replica.importChild("joint#2")

                SceneTreeData.apply(replica, SceneTreeData.writeNode(root, syncOnly = true), syncOnly = true)
                assertTrue(first.enabled)
                assertFalse(second.enabled)
                assertEquals(joint.editPoseData(), second.editPoseData())
                assertVisible(1, second.component(component))

                joint.detach(component)
                joint.enabled = true
                joint.localTransform.set(joint.baseTransform())
                SceneTreeData.apply(replica, SceneTreeData.writeNode(root, syncOnly = true), syncOnly = true)
                assertTrue(second.enabled)
                assertNull(second.component(component))
                assertNull(second.editPoseData())
            }
        }
    }

    @Test
    fun `a file edit cannot merge across the saved state`() {
        HollowIdePrefabDocument(ByteArray(0)).use { document ->
            val root = document.root
            assertTrue(document.edit(SceneEdit.Branch(root.address, "node", null, CompoundTag().apply { putString("name", "node") })))
            val node = checkNotNull(root.child("node"))
            fun move(x: Float) = document.edit(
                SceneEdit.Pose(node.address, node.editPoseData(), SceneTreeData.writePose(TrsTransformF().translate(x, 0f, 0f))),
                "pose",
            )
            assertTrue(move(1f))
            document.markSaved()
            assertTrue(move(2f))
            assertTrue(document.isModified)
            assertTrue(document.history.undo())
            assertEquals(1f, node.localTransform.translation.x)
            assertFalse(document.isModified)
        }
    }

    @Test
    fun `file and tracked scene use the same insert and component edits`() {
        HollowIdePrefabDocument(ScenePrefab.empty().bytes()).use { document ->
            Scene(context).use { server ->
                val remote = server.create("prefab")
                val data = CompoundTag().apply { putString("name", "speaker") }
                val branch = SceneEdit.Branch(document.root.address, "speaker", null, data)
                assertTrue(document.edit(branch))
                assertTrue(branch.applyTo(remote, syncOnly = true))
                val component = SceneEdit.Component(document.root.address.child("speaker"), UUID.randomUUID(), null, SceneComponentData.encode(Visible(6), true))
                assertTrue(document.edit(component))
                assertTrue(component.applyTo(remote, syncOnly = true))
                assertEquals(
                    SceneTreeData.write(document.root, syncOnly = true),
                    SceneTreeData.write(remote, syncOnly = true),
                )
                assertTrue(document.history.undo())
                assertTrue(document.history.undo())
                assertTrue(document.root.children.isEmpty())
                assertTrue(document.history.redo())
                val bytes = document.encode()
                HollowIdePrefabDocument(bytes).use { loaded ->
                    assertEquals("speaker", loaded.root.children.single().name)
                }
            }
        }
    }

    @Test
    fun `imported model child edits have deterministic paths and are not serialized as created children`() {
        val tipDef = NodeDefinition(1, "tip", mutableListOf(), TrsTransformF().translate(1f, 2f, 3f))
        val handDef = NodeDefinition(0, "hand", mutableListOf(tipDef), TrsTransformF()).also { tipDef.parent = it }
        val assetModel = AssetModel(0, listOf(ModelAssetScene(listOf(handDef))), emptySet())
        Scene(context).use { scene ->
            val firstOwner = scene.create("first")
            val firstMount = firstOwner.create("model")
            val secondOwner = scene.create("second")
            val secondMount = secondOwner.create("model")
            ModelSceneInstance.mount(firstMount, assetModel).use { firstInstance ->
                ModelSceneInstance.mount(secondMount, assetModel).use { secondInstance ->
                    val hand1 = assertNotNull(firstMount.children.singleOrNull { it.name == "hand" })
                    val tip1 = assertNotNull(hand1.children.singleOrNull { it.name == "tip" })
                    val hand2 = assertNotNull(secondMount.children.singleOrNull { it.name == "hand" })
                    val tip2 = assertNotNull(hand2.children.singleOrNull { it.name == "tip" })
                    assertTrue(tip1.isImported)
                    assertNotNull(tip1.modelSource)
                    assertEquals(tip1.address.path.drop(1), tip2.address.path.drop(1))

                    val componentId = UUID.randomUUID()
                    val attach = SceneEdit.Component(
                        tip1.address, componentId, null, SceneComponentData.encode(Visible(42), true),
                    )
                    assertTrue(attach.applyTo(firstOwner, syncOnly = false))
                    assertVisible(42, tip1.component(componentId))

                    val pose = SceneEdit.Pose(
                        tip1.address,
                        tip1.editPoseData(),
                        SceneTreeData.writePose(TrsTransformF().translate(4f, 0f, 0f)),
                    )
                    assertTrue(pose.applyTo(firstOwner, syncOnly = false))
                    assertEquals(4f, tip1.localTransform.translation.x)

                    val saved = SceneTreeData.write(firstMount, syncOnly = false)
                    firstInstance.resetPose()
                    assertEquals(1f, tip1.localTransform.translation.x)
                    assertFalse(saved.contains("children"))
                    SceneTreeData.apply(firstMount, saved, syncOnly = false)
                    assertFalse(tip1.isRemoved)
                    assertVisible(42, tip1.component(componentId))
                    assertEquals(4f, tip1.localTransform.translation.x)
                }
            }
        }
    }

    @Test
    fun `default components omit unchanged defaults and record removals until restored`() {
        Scene(context).use { scene ->
            val root = scene.create("root")
            val node = root.create("node")
            val defaultId = UUID.randomUUID()
            node.setDefaultComponent(defaultId, Visible(1))
            assertVisible(1, node.component(defaultId))

            val clean = SceneTreeData.write(node, syncOnly = false)
            assertFalse(clean.contains("ops"))

            node.setComponent(defaultId, Visible(2))
            val edited = SceneTreeData.write(node, syncOnly = false)
            val editedOps = SceneTreeData.readPayload(edited).ops
            assertTrue(editedOps.any { it is PrefabOp.SetComponent && it.id == defaultId })

            node.setComponent(defaultId, Visible(1))
            assertFalse(SceneTreeData.write(node, syncOnly = false).contains("ops"))

            assertTrue(node.detach(defaultId))
            assertNull(node.component(defaultId))
            val removed = SceneTreeData.write(node, syncOnly = false)
            assertTrue(SceneTreeData.readPayload(removed).ops.any { it is PrefabOp.RemoveComponent && it.id == defaultId })

            val replica = root.create("replica")
            replica.setDefaultComponent(defaultId, Visible(1))
            SceneTreeData.apply(replica, removed, syncOnly = false)
            assertNull(replica.component(defaultId))
            replica.setDefaultComponent(defaultId, Visible(1))
            assertNull(replica.component(defaultId))

            SceneTreeData.apply(replica, clean, syncOnly = false)
            assertVisible(1, replica.component(defaultId))
        }
    }

    @Test
    fun `unresolved overrides are dropped when the model is loaded and retained while unloaded`() {
        val prefabId = "$namespace:override_drop".rl
        val bindingId = UUID.randomUUID()
        stored[prefabId] = ScenePrefab.of(
            ops = listOf(
                PrefabOp.AddNode(name = "hand"),
                PrefabOp.AddNode(name = "missing"),
            ),
        )
        Scene(context).use { scene ->
            val template = scene.create("template")
            template.setSceneSource(SceneSource(prefabId.toString()))
            val hand = template.child("hand")!!
            val missing = template.child("missing")!!
            hand.attach(Visible(7), id = bindingId)
            missing.attach(Visible(9), id = bindingId)
            val savedBranch = SceneTreeData.write(template, syncOnly = false)

            stored.remove(prefabId)
            ScenePrefabs.invalidate(context.side, prefabId)
            val unloadedMount = scene.create("unloaded").apply {
                setSceneSource(SceneSource(prefabId.toString()))
            }
            assertFalse(unloadedMount.sourceReady)
            SceneTreeData.apply(unloadedMount, savedBranch, syncOnly = false)
            assertNotNull(unloadedMount.unresolvedOps)

            val holder = scene.create("holder")
            SceneTreeData.apply(holder, savedBranch.copy(), syncOnly = false)
            assertEquals(SceneSource(prefabId.toString()), holder.sceneSource)
            assertFalse(holder.sourceReady)
            assertNotNull(holder.unresolvedOps)

            stored[prefabId] = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "hand")))
            Scene.reloadAll(LogicalSide.SERVER)
            assertTrue(unloadedMount.sourceReady)
            assertTrue(holder.sourceReady)
            val loadedHand = holder.child("hand")!!
            assertVisible(7, loadedHand.component(bindingId))
            assertNull(unloadedMount.unresolvedOps)
            assertNull(holder.unresolvedOps)
        }
    }

    @Test
    fun `only an explicit scene edit publishes a pose change`() {
        Scene(context).use { scene ->
            val root = scene.create("root")
            val bone = root.importChild("bone")
            bone.setModelSource(object : ModelNodeSource {
                override val index = 0
                override val name = "bone"
                override val path = "bone"
                override val hasMesh = false
                override val skinJoints = emptyList<Int>()
                override val restTransform = TrsTransformF()
            })

            var saveEvents = 0
            scene.onChanged.register { if (it.persistent) saveEvents++ }

            bone.localTransform.set(TrsTransformF().translate(2f, 0f, 0f))
            assertEquals(2f, bone.worldTransform.getTranslation().x)
            assertEquals(0, saveEvents)

            val next = SceneTreeData.writePose(TrsTransformF().translate(0f, 5f, 0f))
            assertTrue(SceneEdit.Pose(bone.address, bone.editPoseData(), next).applyTo(root))
            assertTrue(saveEvents > 0)
        }
    }

    @SchemaType
    private class SpyBehavior : Component() {
        @Transient var binds = 0

        override fun onAwake() {
            binds++
        }
    }

    @Test
    fun `SceneSource nodes detect cycles while allowing non-cyclic chains and blank sources`() {
        val aId = "$namespace:cycle_a".rl
        val bId = "$namespace:cycle_b".rl
        stored[aId] = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "hand")))
        stored[bId] = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "tip")))
        Scene(context).use { scene ->
            val root = scene.create("root")
            val blankMount = root.create("blank")
            blankMount.setSceneSource(SceneSource(""))
            assertFalse(blankMount.hasSourceCycle(SceneSource("")))

            val mountA = root.create("a").apply { setSceneSource(SceneSource(aId.toString())) }
            val boneA = mountA.child("hand")!!
            val mountB = boneA.create("b").apply { setSceneSource(SceneSource(bId.toString())) }
            val boneB = mountB.child("tip")!!
            assertTrue(boneB.hasSourceCycle(SceneSource(aId.toString())))
            assertTrue(boneB.hasSourceCycle(SceneSource(bId.toString())))
            assertFalse(boneB.hasSourceCycle(SceneSource("$namespace:cycle_c")))

            var current = root
            repeat(10) { depth ->
                val stepId = "$namespace:chain_$depth".rl
                stored[stepId] = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "node")))
                val step = current.create("m$depth").apply { setSceneSource(SceneSource(stepId.toString())) }
                current = step.child("node")!!
            }
            assertFalse(current.hasSourceCycle(SceneSource("$namespace:chain_10")))
            assertTrue(current.hasSourceCycle(SceneSource("$namespace:chain_0")))
        }
    }

    @Test
    fun `data contexts suppress component behaviors while live contexts activate per side`() {
        val behaviorType = "test:edit_behavior".rl
        ComponentRegistry.register(behaviorType, SpyBehavior::class)
        try {
            Scene(SceneContext.CLIENT_DATA).use { clientData ->
                val spy = SpyBehavior()
                clientData.create("node").attach(spy)
                assertEquals(0, spy.binds)
            }
            Scene(SceneContext.SERVER_DATA).use { serverData ->
                val spy = SpyBehavior()
                serverData.create("node").attach(spy)
                assertEquals(0, spy.binds)
            }
            Scene(SceneContext.SERVER).use { liveServer ->
                val spy = SpyBehavior()
                liveServer.create("node").attach(spy)
                assertEquals(1, spy.binds)
            }

            val firstClient = assertIs<ClientSceneContext>(SceneContext.forSide(LogicalSide.CLIENT))
            val secondClient = assertIs<ClientSceneContext>(SceneContext.forSide(LogicalSide.CLIENT))
            assertNotSame(firstClient, secondClient)
            assertSame(SceneContext.SERVER, SceneContext.forSide(LogicalSide.SERVER))
        } finally {
            ComponentRegistry.unregister(behaviorType)
        }
    }

}
