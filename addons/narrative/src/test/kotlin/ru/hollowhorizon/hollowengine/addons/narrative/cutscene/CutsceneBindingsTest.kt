package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import net.minecraft.nbt.CompoundTag
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor.*
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import java.util.UUID
import kotlin.test.*

class CutsceneBindingsTest {
    private val first = CutsceneLandmark(UUID.randomUUID(), LandmarkKind.NPC)
    private val second = first.copy(uuid = UUID.randomUUID())
    private val path = SceneAddress.external(first.uuid, "Hand")
    private val id = UUID.randomUUID()
    private val track = PropertyAnimationTrack(path, id, "weight", valueType = "test:float")
    private val animation = AnimationAsset(
        nodes = listOf(NodeAnimationTrack(property = NodeTrackProperty.POSITION, target = SceneAddress.scene(first.uuid))),
        properties = listOf(track),
        clips = listOf(AnimationClipPlacement(clip = "test:wave.anim", target = path)),
    )
    private val asset = CutsceneAsset(animation = animation, participants = listOf(first))
    private val field = BindingField("test:float", 1)
    private val component = BindingComponent(id, "test:joint", mapOf("weight" to field))
    private fun entry(key: CutsceneLandmark, spec: BindingComponent = component) = BindingEntry(
        key, "Smith", "smith", "test:map", BodyState.UNLOADED, CutsceneBasis(),
        listOf(BindingNode(path.local(), listOf(spec)), BindingNode(SceneAddress.scene(), emptyList())),
    )

    @Test
    fun `only the origin picker accepts a surface and keeps the exact hit and orientation through undo`() {
        val pose = CutsceneBasis.atYaw(1f, 2f, 3f, 38f)
        val scene = CutsceneAsset(placement = CutscenePlacement("test:map", first))
        val point = Vec3(-0.125, 64.5, 1234567.875)
        CutsceneSceneDocument("assets/test/cutscenes/room.cut", scene, CutsceneStorage.encode(scene)).use { doc ->
            doc.refresh(CutsceneLocation("test:map", mapOf(first.uuid to LoadedLandmark(first, "Smith", pose))))
            doc.bindings.show(Pick.ADD, inWorld = true)
            doc.pickSurface(point)
            assertEquals(scene.placement, doc.placement)
            assertTrue(doc.cancelInteraction())
            assertFalse(doc.cancelInteraction())
            assertFalse(doc.history.canUndo)
            doc.bindings.show(Pick.ORIGIN, inWorld = true)
            doc.pickSurface(point)
            assertFalse(doc.pickingParticipant)
            val offset = pose.copy(x = point.x, y = point.y, z = point.z)
            assertEquals(CutscenePlacement("test:map", offset = offset), doc.placement)
            assertTrue(doc.history.undo())
            assertEquals(scene.placement, doc.placement)
        }
    }

    @Test
    fun `copy uses the map origin and omits the body scripts and external constraints`() {
        val original = CutsceneAsset(placement = CutscenePlacement("test:map", offset = CutsceneBasis(90.0, 0.0, 0.0)))
        val data = CompoundTag().apply { put("target", NBTFormat.serialize(SceneAddress.serializer(), path)) }
        val source = ScenePrefab.of(ops = listOf(
            PrefabOp.AddNode(name = "Hand"),
            PrefabOp.SetComponent(id = UUID.randomUUID(), component = CompoundTag(), isScene = true),
            PrefabOp.SetComponent(id = UUID.randomUUID(), component = CompoundTag().apply { put("data", data) }),
            PrefabOp.SetComponent(id = UUID.randomUUID(), component = CompoundTag().apply { putString("type", "hollowengine:node/test_003aactor.node.kts") }),
        ))
        val row = entry(first).copy(source = source, rootName = "Model", basis = CutsceneBasis(92.0, 3.0, 0.0))
        val file = "assets/test/cutscenes/room.cut"
        CutsceneSceneDocument(file, original, CutsceneStorage.encode(original)).use { doc ->
            doc.refresh(CutsceneLocation("test:map", emptyMap()))
            assertTrue(doc.requestCopy(row))
            assertFalse(doc.history.canUndo)
            doc.bindings.dismiss()
            assertEquals(original, doc.asset)
            assertTrue(doc.requestCopy(row))
            assertTrue(doc.confirmCopy("Model", hideOriginal = false))
            val copied = doc.asset
            assertTrue(copied.participants.isEmpty())
            assertTrue(copied.scene.ops.none { it is PrefabOp.SetComponent })
            assertEquals(listOf("Model", "Hand"), copied.scene.ops.filterIsInstance<PrefabOp.AddNode>().map { it.name })
            assertFalse(doc.canInsertCopy("Model"))
            assertEquals(copied, CutsceneStorage.read(doc.encode(), file))
            assertTrue(doc.history.undo())
            assertEquals(original, doc.asset)
        }
    }

    @Test
    fun `registry identity is independent of names and distinguishes unavailable bodies`() {
        val row = entry(first)
        assertNull(row.problem(first, "test:map"))
        assertEquals(BindingProblem.INCOMPATIBLE, row.problem(second, "test:map"))
        assertEquals(BindingProblem.MISSING, null.problem(first, "test:map"))
        assertEquals(BindingProblem.DIMENSION, row.problem(first, "test:other"))
        assertEquals(BindingProblem.DEAD, row.copy(state = BodyState.DEAD).problem(first, "test:map"))
        assertFailsWith<IllegalArgumentException> { asset.copy(participants = listOf(first, first)) }
    }

    @Test
    fun `replacement checks paths and component identity type and fields`() {
        val use = asset.dependencies(first.uuid) { null }.single { it.property != null }
        val original = entry(first)
        assertTrue(use.compatible(entry(second), original))
        assertFalse(use.compatible(entry(second).copy(nodes = emptyList()), original))
        for (invalid in listOf(component.copy(id = UUID.randomUUID()), component.copy(type = "test:other"),
            component.copy(fields = emptyMap()), component.copy(fields = mapOf("weight" to field.copy(type = "test:text"))))) {
            assertFalse(use.compatible(entry(second, invalid), original))
        }
    }

    @Test
    fun `repair rewrites only local placements and does not change shared clips`() {
        val child = AnimationAsset(nodes = listOf(NodeAnimationTrack(property = NodeTrackProperty.ROTATION,
            target = SceneAddress.self("Finger"))))
        assertTrue(asset.dependencies(first.uuid) { child }.any { it.address == path.child("Finger") })
        val repaired = asset.replaceParticipant(first, second)
        assertEquals(path.withOwner(second.uuid), repaired.animation.clips.single().target)
        assertEquals(SceneAddress.self("Finger"), child.nodes.single().target)
        assertEquals(SceneAddress.scene(second.uuid), repaired.animation.nodes.single().target)
        assertEquals(path.withOwner(second.uuid), repaired.animation.properties.single().target)
        assertEquals(path, animation.properties.single().target)
    }

    @Test
    fun `a direct external reference in a shared clip is never silently rebound`() {
        val child = AnimationAsset(properties = listOf(track))
        val source = asset.copy(animation = AnimationAsset(clips = listOf(AnimationClipPlacement(clip = "test:shared.anim"))))
        val uses = source.dependencies(first.uuid) { child }
        assertEquals(source.animation.clips.single().id, uses.single().sharedPlacement)
        assertFailsWith<IllegalArgumentException> { source.replaceParticipant(first, second, uses) }
        assertTrue(source.replaceParticipant(first, null, uses).animation.clips.isEmpty())
        assertEquals(path, child.properties.single().target)
    }

    @Test
    fun `binding response keeps unloaded identity hierarchy and field types through serialization`() {
        val reply = BindingReply("request", true, listOf(entry(first), entry(second)))
        val data = NBTFormat.serialize(BindingReply.serializer(), reply)
        val restored = NBTFormat.deserialize(BindingReply.serializer(), data)
        assertEquals(reply.entries, restored.entries)
        assertEquals(reply.request, restored.request)
    }

    @Test
    fun `constraint payload is copied on repair and removed only with its dependencies`() {
        val data = CompoundTag().apply { put("target", NBTFormat.serialize(SceneAddress.serializer(), path)) }
        val tag = CompoundTag().apply { put("data", data) }
        val op = PrefabOp.SetComponent(id = UUID.randomUUID(), component = tag)
        val source = asset.copy(scene = ScenePrefab.of(ops = listOf(op)))
        val replaced = source.replaceParticipant(first, second)
        val payload = (replaced.scene.ops.single() as PrefabOp.SetComponent).component.getCompound("data")
        assertEquals(path.withOwner(second.uuid), NBTFormat.deserialize(SceneAddress.serializer(), payload.getCompound("target")))
        assertEquals(path, NBTFormat.deserialize(SceneAddress.serializer(), data.getCompound("target")))
        val removed = source.replaceParticipant(first, null)
        assertTrue(removed.scene.ops.isEmpty())
        assertTrue(removed.animation.clips.isEmpty())
        assertTrue(removed.animation.properties.isEmpty())
        assertTrue(removed.animation.nodes.isEmpty())
    }

    @Test
    fun `participant and tracks round trip and undo as a single operation`() {
        val file = "assets/test/cutscenes/room.cut"
        val bytes = CutsceneStorage.encode(asset)
        val saved = CutsceneStorage.read(bytes, file)
        assertEquals(asset.participants, saved.participants)
        CutsceneSceneDocument(file, saved, bytes).use { doc ->
            val next = doc.asset.replaceParticipant(first, second)
            doc.applyBindings(next)
            assertEquals(next, CutsceneStorage.read(doc.encode(), file))
            assertTrue(doc.history.undo())
            assertFalse(doc.history.canUndo)
            assertEquals(saved, doc.asset)
            assertFalse(doc.isModified)
            assertTrue(doc.history.redo())
            assertEquals(next, doc.asset)
            doc.bindings.open()
            assertNull(doc.autosaveSnapshot())
            doc.bindings.edit(doc.asset.replaceParticipant(second, null))
            doc.bindings.finish(false)
            assertEquals(next, doc.asset)
        }
    }
}
