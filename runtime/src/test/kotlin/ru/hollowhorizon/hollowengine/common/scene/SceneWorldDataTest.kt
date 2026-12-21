package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.SerialName
import kotlinx.serialization.Transient
import net.minecraft.nbt.CompoundTag
import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.common.entities.objects.SceneBranchTransfer
import ru.hollowhorizon.hollowengine.api.Local
import ru.hollowhorizon.hollowengine.api.Persistent
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.attachments.sync.SceneFieldSync
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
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
        @Persistent var opening = 0f
        @Syncable var color = 0
        @Transient @Syncable var progress = 0f
        var label = "initial"
        @Local var manual = 0
        @Local var observed = -1
        @Local var capturePose = false
        @Local var captureField = false
        override fun onAwake() { observed = count + manual }
        override fun onSave(tag: CompoundTag) {
            if (captureField) tag.putFloat("field", opening)
            if (capturePose) tag.putFloat("opening", (owner as SceneObject).localTransform.translation.x)
            if (manual != 0) tag.putInt("manual", manual)
        }
        override fun onLoad(tag: CompoundTag) { manual = tag.getInt("manual") }
    }

    @Registerable
    @Persistent
    @SerialName("placement:marker")
    class Marker : Component() {
        var label = "default"
    }

    private val source = TestPrefabSource("placement")
    private val room = "placement:room".rl
    private val door = "placement:door".rl
    private val placement = UUID.randomUUID()
    private val component = UUID.randomUUID()
    private val leaf = UUID.randomUUID()

    @BeforeTest
    fun setup() {
        ComponentRegistry.registerAnnotated(Counter::class.java)
        ComponentRegistry.registerAnnotated(Marker::class.java)
        ScenePrefabs.register(source)
    }

    @AfterTest
    fun teardown() {
        ScenePrefabs.unregister(source.namespace)
        ComponentRegistry.unregister("placement:marker".rl)
        ComponentRegistry.unregister("placement:counter".rl)
    }

    private fun door(name: String, label: String) = ScenePrefab.of(ops = listOf(
        PrefabOp.AddNode(name = name),
        PrefabOp.SetComponent(listOf(name), component,
            assertNotNull(SceneComponentData.encode(Counter().also { it.label = label }, false))),
    ))

    private fun SceneObject.counter() = children.single().component(component) as Counter

    @Test
    fun reloadKeepsPerInstanceOverridesAndResetUsesTheNewDefinition() {
        source.files[door] = door("leaf", "wood")
        Scene(SceneContext.SERVER).use { scene ->
            val left = scene.create("left")
            val right = scene.create("right")
            for (root in listOf(left, right)) root.setSceneSource(SceneSource(door.toString()))
            left.counter().label = "painted"
            left.counter().count = 8
            source.files[door] = door("leaf", "metal")
            ScenePrefabs.invalidate(LogicalSide.SERVER, door)
            Scene.reloadDependentSources(LogicalSide.SERVER, door)
            assertEquals("painted", left.counter().label)
            assertEquals(8, left.counter().count)
            assertEquals("metal", right.counter().label)

            val leaf = left.children.single()
            val original = assertNotNull(leaf.createDefaultComponent(component))
            (original.data as Counter).label = "preview"
            SceneComponentData.apply(leaf, CompoundTag(), syncOnly = false)
            assertEquals("metal", left.counter().label)
            assertEquals("metal", right.counter().label)
        }
    }

    @Test
    fun nestedMountsRestoreIndependentlyAfterRenameAndSourceOutage() {
        source.files[room] = ScenePrefab.of(ops = listOf(
            PrefabOp.AddNode(name = "left", source = door.toString()),
            PrefabOp.AddNode(name = "right", source = door.toString()),
        ))
        source.files[door] = door("leaf", "old")
        val saved = Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("room")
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
            val root = scene.create("room")
            SceneWorldData.apply(root, saved)
            assertEquals(saved, SceneWorldData.write(root))
            source.files[door] = door("leaf", "new")
            Scene.reloadDependentSources(LogicalSide.SERVER, door)
            val left = root.children[0].counter()
            assertEquals(13, left.observed)
            assertFalse(left.isActive)
            assertEquals("new", left.label)
            assertEquals(9, root.children[1].counter().observed)
            val duplicate = assertNotNull(SceneWorldData.write(scene, root))
            SceneWorldData.duplicate(duplicate)
            Scene(SceneContext.SERVER).use { copy ->
                SceneWorldData.apply(copy, duplicate)
                assertEquals(0, copy.children.single().children.first().counter().observed)
            }
        }
    }

    @Test
    fun variantOverridesOnlyEditedFieldsAndUndoRestoresTheBase(@TempDir project: File) {
        val sandbox = ScenePrefabs.sandbox
        ScenePrefabs.reloadSandbox(SandboxPrefabSource(project, "worldtest"))
        try {
            source.files[door] = door("leaf", "old")
            val saved = Scene(SceneContext.SERVER).use { scene ->
                val root = scene.create("door")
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
            source.files[door] = door("leaf", "new")
            ScenePrefabs.invalidate(LogicalSide.SERVER, door)
            Scene(SceneContext.SERVER).use { scene ->
                val root = scene.create("door")
                SceneWorldData.apply(root, saved)
                assertEquals(9, root.counter().color)
                assertEquals(7, root.counter().observed)
                assertEquals("new", root.counter().label)
                source.files[door] = door("leaf", "reloaded")
                Scene.reloadDependentSources(LogicalSide.SERVER, door)
                assertEquals("reloaded", root.counter().label)
                assertEquals(9, root.counter().color)
                assertEquals(7, root.counter().count)
                source.files[door] = door("leaf", "again")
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
            val saved = Scene(SceneContext.SERVER).use { from ->
                Scene(SceneContext.SERVER).use { to ->
                    val root = from.create("room")
                    val target = to.create("hall")
                    SceneWorldVariant.spawn(root, ScenePrefab.of(ops = listOf(
                        PrefabOp.AddNode(name = "door", source = door.toString())
                    )))
                    val counter = root.children.single().counter()
                    counter.count = 8
                    counter.manual = 3
                    counter.label = "runtime"
                    assertNotNull(SceneBranchTransfer.transferBranch(root, Vector3d(), root.children.single().address, target, Vector3d(), target.address))
                    val moved = target.children.single().counter()
                    assertEquals(11, moved.observed)
                    assertEquals("runtime", moved.label)
                    assertTrue(root.children.isEmpty())
                    assertNotNull(SceneWorldData.write(target))
                }
            }
            Scene(SceneContext.SERVER).use { scene ->
                val root = scene.create("hall")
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
            val root = scene.create("door")
            root.setSceneSource(SceneSource(door.toString()))
            root.counter().count = 4
            assertNotNull(SceneWorldData.write(root))
        }
        ComponentRegistry.unregister("placement:counter".rl)
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("door")
            SceneWorldData.apply(root, saved)
            assertEquals(saved, SceneWorldData.write(root))
            ComponentRegistry.registerAnnotated(Counter::class.java)
            SceneBindingCleanup.cleanup(scene)
            assertEquals(4, root.counter().observed)
        }
    }

    @Test
    fun worldSaveProjectsAnimatedPersistentFieldsWithoutStoppingPlayback() {
        source.files[door] = door("leaf", "wood")
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("door")
            root.setSceneSource(SceneSource(door.toString()))
            val node = root.children.single()
            val counter = root.counter()
            counter.opening = 2f
            counter.captureField = true
            val track = PropertyAnimationTrack(
                target = node.address, componentId = component, property = "opening",
                curves = listOf(TrackCurve(keys = listOf(CurveKey(0f, 10f, CurveInterpolation.LINEAR)))),
            )
            val moment = AnimationMoment(AnimationAsset(properties = listOf(track)), 0f, 0.5f)
            val player = AnimationScenePlayer()
            player.apply(root, null, listOf(moment))
            assertSame(counter, root.counter())
            assertEquals(6f, counter.opening)
            counter.opening = 4f
            player.apply(root, null, listOf(moment))
            assertEquals(6f, counter.opening)
            val state = assertNotNull(SceneWorldData.write(root)).getCompound("state")
            assertEquals(2f, state.getCompound(state.allKeys.single()).getCompound("fields").getFloat("opening"))
            assertEquals(6f, state.getCompound(state.allKeys.single()).getCompound("section").getFloat("field"))
            assertEquals(6f, counter.opening)
            player.clear()
            assertEquals(2f, counter.opening)
        }
    }

    @Test
    fun manualSaveReadsAnimatedPoseWhileRestPoseRemainsAvailable() {
        source.files[door] = door("leaf", "wood")
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("door")
            root.setSceneSource(SceneSource(door.toString()))
            val leaf = root.children.single()
            val initial = leaf.localTransform.translation.x
            root.counter().capturePose = true
            val track = NodeAnimationTrack(target = SceneAddress.self(leaf.name), property = NodeTrackProperty.POSITION,
                curves = listOf(TrackCurve(keys = listOf(CurveKey(0f, 9f)))))
            SceneAnimationBinding.bind(root, AnimationAsset(nodes = listOf(track)), emptyMap()).use {
                it.evaluate(0f)
                assertEquals(9f, leaf.localTransform.translation.x)
                val state = assertNotNull(SceneWorldData.write(root)).getCompound("state")
                val section = state.getCompound(state.allKeys.single()).getCompound("section")
                assertEquals(9f, section.getFloat("opening"))
                assertEquals(initial, leaf.restPose().translation.x)
                assertEquals(9f, leaf.localTransform.translation.x)
            }
        }
    }

    @Test
    fun manualSaveReadsTheActualPoseAfterTheLastWriter() {
        source.files[door] = door("leaf", "wood")
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("door")
            root.setSceneSource(SceneSource(door.toString()))
            val leaf = root.children.single()
            val counter = root.counter()
            counter.capturePose = true
            leaf.localTransform.translate(9f, 0f, 0f)
            leaf.localTransform.translation.x = 2f
            leaf.localTransform.markDirty()
            leaf.enabled = false
            assertEquals(2f, leaf.worldTransform.m03)
            assertFalse(leaf.enabled)
            val state = assertNotNull(SceneWorldData.write(root)).getCompound("state")
            val section = state.getCompound(state.allKeys.single()).getCompound("section")
            assertEquals(2f, section.getFloat("opening"))
        }
    }

    @Test
    fun replacementRestoresOnlyOptedInFieldsAndManualStateBeforeAwake() {
        source.files[door] = door("leaf", "wood")
        val id = UUID.randomUUID()
        val saved = Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("door")
            root.setSceneSource(SceneSource(door.toString()))
            val node = root.children.single()
            assertTrue(node.detach(component))
            node.addComponent<Counter>(id, enabled = false) {
                count = 7
                manual = 3
                label = "temporary"
            }
            assertNotNull(SceneWorldData.write(root))
        }
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("restored")
            SceneWorldData.apply(root, saved)
            val node = root.children.single()
            assertNull(node.component(component))
            val restored = assertIs<Counter>(node.component(id))
            assertEquals(10, restored.observed)
            assertEquals("initial", restored.label)
            assertFalse(restored.isActive)
            assertEquals(saved, SceneWorldData.write(root))
            node.detach(id)
            assertEquals(1, assertNotNull(SceneWorldData.write(root)).getCompound("state").size())
        }
    }

    @Test
    fun animationAttachmentsAndVisibilityStayOutOfAutosaves() {
        source.files[room] = ScenePrefab.empty()
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("room")
            root.setSceneSource(SceneSource(room.toString()))
            val before = assertNotNull(SceneWorldData.write(root))
            val animation = AnimationAsset(
                attachments = listOf(AnimationAttachment(
                    SceneAddress.self(), component, assertNotNull(SceneComponentData.encode(Counter(), true)),
                )),
                nodes = listOf(NodeAnimationTrack(
                    target = SceneAddress.self(), property = NodeTrackProperty.ENABLED,
                    curves = listOf(TrackCurve(0, keys = listOf(CurveKey(0f, 0f)))),
                )),
            )
            val player = AnimationScenePlayer()
            player.apply(root, null, listOf(AnimationMoment(animation, 0f, 1f)))
            assertEquals(before, SceneWorldData.write(root))
            assertFalse(root.enabled)
            assertNotNull(root.component(component))
            player.clear()
            assertNull(root.component(component))
            assertTrue(root.enabled)
            assertEquals(before, SceneWorldData.write(root))
        }
    }

    @Test
    fun localAttachmentSurvivesWithoutPrefabOrNetworkReplication() {
        val saved = Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("host")
            root.attachLocal(Counter().apply { count = 12 }, component)
            assertNotNull(SceneWorldData.write(root))
        }
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("host")
            SceneWorldData.apply(root, saved)
            assertTrue(root.isLocal(component))
            assertEquals(12, assertIs<Counter>(root.component(component)).observed)
            assertEquals(saved, SceneWorldData.write(root))
        }
    }

    @Test
    fun classMarkerKeepsIdentityButNotConfigurationThroughMissingAddonAndEscapedPath() {
        val name = "left/hand%2F#1"
        source.files[room] = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = name)))
        val saved = Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("host")
            root.setSceneSource(SceneSource(room.toString()))
            root.children.single().addComponent<Marker>(component) { label = "temporary" }
            assertNotNull(SceneWorldData.write(root))
        }
        ComponentRegistry.unregister("placement:marker".rl)
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("host")
            SceneWorldData.apply(root, saved)
            assertEquals(saved, SceneWorldData.write(root))
            ComponentRegistry.registerAnnotated(Marker::class.java)
            SceneBindingCleanup.cleanup(scene)
            val node = root.children.single()
            assertEquals("default", assertIs<Marker>(node.component(component)).label)
            node.detach(component)
            assertFalse(assertNotNull(SceneWorldData.write(root)).contains("state"))
        }
    }

    @Test
    fun runtimeChildrenAndTheirMountedPrefabsDoNotEnterThePlacement() {
        source.files[room] = ScenePrefab.of(ops = emptyList())
        source.files[door] = door("leaf", "wood")
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("room")
            root.setSceneSource(SceneSource(room.toString()))
            val before = assertNotNull(SceneWorldData.write(root))
            val child = root.create("script-created")
            child.setSceneSource(SceneSource(door.toString()))
            child.counter().count = 9
            assertEquals(before, SceneWorldData.write(root))
        }
    }

    @Test
    fun placementOmitsRigAndRejectsLegacyInputBeforeMutation() {
        source.files[room] = ScenePrefab.of(ops = List(200) { PrefabOp.AddNode(name = "bone$it") })
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("room")
            assertNull(SceneWorldData.write(root))
            root.setSceneSource(SceneSource(room.toString()))
            root.children.first().localTransform.set(TrsTransformF().translate(9f, 0f, 0f))
            val saved = assertNotNull(SceneWorldData.write(root))
            assertEquals(setOf("prefab"), saved.allKeys)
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
        assertEquals(0, source.readsOf(room))
        val first = ScenePrefabs.get(room)
        assertSame(first, ScenePrefabs.get(room))
        ScenePrefabs.get(room, LogicalSide.CLIENT)
        assertEquals(2, source.readsOf(room))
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
