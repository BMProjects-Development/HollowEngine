package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.SerialName
import kotlinx.serialization.Transient
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.common.entities.objects.SceneBranchTransfer
import ru.hollowhorizon.hollowengine.api.Local
import ru.hollowhorizon.hollowengine.api.Persistent
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.io.File
import java.util.UUID
import org.junit.jupiter.api.io.TempDir
import kotlin.test.*

class SceneWorldDataTest {
    @Registerable
    @SerialName("placement:counter")
    class Counter : Component() {
        @Persistent var count = 0
        @Syncable var color = 0
        @Transient @Syncable var progress = 0f
        var label = "initial"
        @Local var manual = 0
        @Local var observed = -1
        override fun onAwake() { observed = count + manual }
        override fun onSave(tag: CompoundTag) { if (manual != 0) tag.putInt("manual", manual) }
        override fun onLoad(tag: CompoundTag) { manual = tag.getInt("manual") }
    }

    private val source = object : PrefabSource {
        override val namespace = "placement"
        val files = mutableMapOf<ResourceLocation, ScenePrefab>()
        var reads = 0
        override fun list() = files.keys.toList()
        override fun read(id: ResourceLocation): ScenePrefab? = files[id]?.also { reads++ }
    }
    private val room = "placement:room".rl
    private val door = "placement:door".rl
    private val placement = UUID.randomUUID()
    private val component = UUID.randomUUID()
    private val leaf = UUID.randomUUID()

    @BeforeTest
    fun setup() {
        ComponentDescriptorRegistry.registerAnnotated(Counter::class.java)
        ScenePrefabs.register(source)
    }

    @AfterTest
    fun teardown() {
        ScenePrefabs.unregister(source.namespace)
        ComponentDescriptorRegistry.unregisterDescriptor("placement:counter".rl)
    }

    private fun door(name: String, label: String) = ScenePrefab.of(ops = listOf(
        PrefabOp.AddNode(name = name, id = leaf),
        PrefabOp.SetComponent(listOf(ScenePathSegment(name)), component,
            assertNotNull(SceneComponentData.encode(Counter().also { it.label = label }, false))),
    ))

    private fun SceneObject.counter() = children.single().component(component) as Counter

    @Test
    fun nestedMountsRestoreIndependentlyAfterRenameAndSourceOutage() {
        source.files[room] = ScenePrefab.of(ops = listOf(
            PrefabOp.AddNode(name = "left", source = door.toString()),
            PrefabOp.AddNode(name = "right", source = door.toString()),
        ))
        source.files[door] = door("leaf", "old")
        val saved = Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("room", placement)
            root.setSceneSource(SceneSource(room.toString()))
            root.children[0].counter().count = 5
            root.children[0].counter().manual = 8
            root.children[1].counter().count = 9
            assertNotNull(SceneWorldData.write(root))
        }
        assertEquals(2, saved.getCompound("state").size())
        source.files.remove(door)
        ScenePrefabs.invalidate(LogicalSide.SERVER, door)
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("room", placement)
            SceneWorldData.apply(root, saved)
            assertEquals(saved, SceneWorldData.write(root))
            source.files[door] = door("renamed", "new")
            Scene.reloadDependentSources(LogicalSide.SERVER, door)
            val left = root.children[0].counter()
            assertEquals(13, left.observed)
            assertFalse(left.isActive)
            assertEquals("new", left.label)
            assertEquals(9, root.children[1].counter().observed)
            val duplicate = saved.copy()
            val id = UUID.randomUUID()
            SceneWorldData.duplicate(duplicate, id)
            val copy = scene.create("copy", id)
            SceneWorldData.apply(copy, duplicate)
            assertEquals(0, copy.children.first().counter().observed)
        }
    }

    @Test
    fun variantOverridesOnlyEditedFieldsAndUndoRestoresTheBase(@TempDir project: File) {
        val sandbox = ScenePrefabs.sandbox
        ScenePrefabs.reloadSandbox(SandboxPrefabSource(project, "worldtest"))
        try {
            source.files[door] = door("leaf", "old")
            val saved = Scene(SceneContext.SERVER).use { scene ->
                val root = scene.create("door", placement)
                root.setSceneSource(SceneSource(door.toString()))
                val node = root.children.single()
                root.counter().count = 7
                val visible = assertNotNull(node.editComponentData(component, true))
                val forged = visible.copy().also { it.getCompound("data").putInt("count", 100) }
                val rejected = SceneEdit.Component(node.address, component, visible, forged)
                assertFalse(SceneWorldVariant.edit(root, rejected, true) { error("Private field accepted") })
                assertNull(root.worldVariant)
                val temporary = visible.copy().also { it.getCompound("data").putFloat("progress", 0.75f) }
                val update = SceneEdit.Component(node.address, component, visible, temporary)
                assertTrue(SceneWorldVariant.edit(root, update, true) { update.applyTo(root, true) })
                assertEquals(0.75f, root.counter().progress)
                assertNull(root.worldVariant)
                val before = assertNotNull(node.editComponentData(component, false))
                val after = before.copy().also { it.getCompound("data").putInt("color", 9) }
                val change = SceneEdit.Component(node.address, component, before, after)
                fun apply(edit: SceneEdit) = SceneWorldVariant.edit(root, edit, false) { edit.applyTo(root) }
                assertTrue(apply(change))
                val record = assertNotNull(SceneWorldData.write(root))
                assertTrue(record.contains("variant"))
                assertFalse(record.contains("prefab"))
                assertFalse(apply(change))
                assertTrue(apply(change.inverse()))
                assertEquals(door.toString(), SceneWorldData.write(root)?.getString("prefab"))
                record
            }
            source.files[door] = door("changed", "new")
            ScenePrefabs.invalidate(LogicalSide.SERVER, door)
            Scene(SceneContext.SERVER).use { scene ->
                val root = scene.create("door", placement)
                SceneWorldData.apply(root, saved)
                assertEquals(9, root.counter().color)
                assertEquals(7, root.counter().observed)
                assertEquals("new", root.counter().label)
                source.files[door] = door("changed", "reloaded")
                Scene.reloadDependentSources(LogicalSide.SERVER, door)
                assertEquals("reloaded", root.counter().label)
                assertEquals(9, root.counter().color)
                assertEquals(7, root.counter().count)
                source.files[door] = door("changed", "again")
                root.reloadSceneSource()
                assertEquals("again", root.counter().label)
                assertEquals(7, root.counter().count)
                val other = scene.create("other")
                other.setSceneSource(SceneSource(door.toString()))
                assertEquals(0, other.counter().color)
            }
        } finally {
            ScenePrefabs.reloadSandbox(sandbox)
        }
    }

    @Test
    fun transferMovesTheAuthoredBranchAndKeepsRuntimeDataOutOfItsResource(@TempDir project: File) {
        val sandbox = ScenePrefabs.sandbox
        ScenePrefabs.reloadSandbox(SandboxPrefabSource(project, "worldtest"))
        try {
            source.files[door] = door("leaf", "original")
            val branch = UUID.randomUUID()
            val destination = UUID.randomUUID()
            val saved = Scene(SceneContext.SERVER).use { from ->
                Scene(SceneContext.SERVER).use { to ->
                    val root = from.create("room", placement)
                    val target = to.create("hall", destination)
                    SceneWorldVariant.spawn(root, ScenePrefab.of(ops = listOf(
                        PrefabOp.AddNode(name = "door", id = branch, source = door.toString())
                    )))
                    val counter = root.children.single().counter()
                    counter.count = 8
                    counter.manual = 3
                    counter.label = "runtime"
                    assertNotNull(SceneBranchTransfer.transferBranch(root, Vector3d(), branch, target, Vector3d(), target.address))
                    val moved = target.children.single().counter()
                    assertEquals(11, moved.observed)
                    assertEquals("runtime", moved.label)
                    assertTrue(root.children.isEmpty())
                    assertNotNull(SceneWorldData.write(target))
                }
            }
            Scene(SceneContext.SERVER).use { scene ->
                val root = scene.create("hall", destination)
                SceneWorldData.apply(root, saved)
                val restored = root.children.single().counter()
                assertEquals(11, restored.observed)
                assertEquals("original", restored.label)
            }
        } finally {
            ScenePrefabs.reloadSandbox(sandbox)
        }
    }

    @Test
    fun missingComponentKeepsItsSectionUntilTheAddonReturns() {
        source.files[door] = door("leaf", "original")
        val saved = Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("door", placement)
            root.setSceneSource(SceneSource(door.toString()))
            root.counter().count = 4
            assertNotNull(SceneWorldData.write(root))
        }
        ComponentDescriptorRegistry.unregisterDescriptor("placement:counter".rl)
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("door", placement)
            SceneWorldData.apply(root, saved)
            assertEquals(saved, SceneWorldData.write(root))
            ComponentDescriptorRegistry.registerAnnotated(Counter::class.java)
            SceneBindingCleanup.cleanup(scene)
            assertEquals(4, root.counter().observed)
        }
    }

    @Test
    fun placementOmitsRigAndRejectsLegacyInputBeforeMutation() {
        source.files[room] = ScenePrefab.of(ops = List(200) { PrefabOp.AddNode(name = "bone$it") })
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("room", placement)
            assertNull(SceneWorldData.write(root))
            root.setSceneSource(SceneSource(room.toString()))
            root.children.first().persistedTransform.apply {
                translation.x = 9f
                markDirty()
            }
            val saved = assertNotNull(SceneWorldData.write(root))
            assertEquals(setOf("id", "prefab"), saved.allKeys)
            assertFailsWith<IllegalArgumentException> {
                SceneWorldData.apply(root, CompoundTag().apply { putString("base", "placement:other") })
            }
            assertEquals(200, root.children.size)
            assertEquals(9f, root.children.first().localTransform.translation.x)
        }
    }

    @Test
    fun definitionsAreLazySharedAndScopedBySideAndVersion() {
        source.files[room] = ScenePrefab.empty()
        assertTrue(room in ScenePrefabs.list())
        assertEquals(0, source.reads)
        val first = ScenePrefabs.get(room)
        assertSame(first, ScenePrefabs.get(room))
        ScenePrefabs.get(room, LogicalSide.CLIENT)
        assertEquals(2, source.reads)
        source.files[room] = ScenePrefab.empty()
        ScenePrefabs.invalidate(LogicalSide.SERVER, room)
        assertNotSame(first, ScenePrefabs.get(room))
        assertSame(first, ScenePrefabs.get(room, LogicalSide.CLIENT))
        val cache = PrefabCache(0)
        val held = cache.get(LogicalSide.SERVER, room) { ScenePrefab.empty() }
        assertSame(held, cache.get(LogicalSide.SERVER, room) { error("Live definition lost") })
        cache.invalidate()
    }
}
