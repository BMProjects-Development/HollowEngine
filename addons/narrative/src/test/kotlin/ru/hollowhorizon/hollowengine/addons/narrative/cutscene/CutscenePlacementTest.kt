package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import ru.hollowhorizon.hollowengine.common.scene.worldPosition
import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor.CutsceneSceneDocument
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.deg
import java.util.UUID
import kotlin.test.*

class CutscenePlacementTest {
    private val map = "test:level"
    private val path = "assets/test/cutscenes/room.cut"
    private val first = LoadedLandmark(CutsceneLandmark(UUID.randomUUID(), LandmarkKind.OBJECT), "Gate",
        CutsceneBasis(32.0, 60.0, -48.0))
    private val second = LoadedLandmark(CutsceneLandmark(UUID.randomUUID(), LandmarkKind.NPC), "Gate",
        CutsceneBasis(-80.0, 64.0, 16.0, QuatF((-90f).deg, Vec3f.Y_AXIS)))
    private val actors = listOf(first, second).associateBy { it.key.uuid }
    private val location = CutsceneLocation(map, actors)
    private val start = CutscenePlacement(map, first.key)
    private val curve = TrackCurve(keys = listOf(
        CurveKey(0f, 1f, outTime = 0.2f, outValue = 3.2f),
        CurveKey(1f, 4f, inTime = -0.5f, inValue = -1f),
    ))
    private val asset = CutsceneAsset(
        scene = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "prop"))),
        animation = AnimationAsset(duration = 1f, nodes = listOf(
            NodeAnimationTrack(target = SceneAddress.self("prop"), property = NodeTrackProperty.POSITION, curves = listOf(curve))
        )), placement = start,
    )

    private fun read(bytes: ByteArray) = assertIs<CutsceneAsset>(CutsceneStorage.read(bytes, path))
    private fun launch(data: CutsceneAsset, world: CutsceneLocation = location) =
        CutsceneRun(path, data, context = SceneContext.CLIENT_DATA, location = world)

    @Test
    fun `player background is independent of placement and participates in undo`() {
        val original = CutsceneStorage.encode(asset)
        CutsceneSceneDocument(path, asset, original).use { doc ->
            assertTrue(doc.previewWorldBackground)
            doc.setPlayerBackground(false)
            assertFalse(doc.previewWorldBackground)
            assertEquals(asset.copy(playerBackground = false), read(doc.encode()))
            assertTrue(doc.history.undo())
            assertEquals(asset, read(doc.encode()))
        }
    }

    @Test
    fun `a rotated preview is local and applying it is one undo step`() {
        val original = CutsceneStorage.encode(asset)
        CutsceneSceneDocument(path, asset, original).use { doc ->
            doc.refresh(location)
            doc.preview(second)
            assertEquals(-80.0, doc.previewSpace!!.position.x)
            assertFalse(doc.isModified)
            assertFalse(doc.history.canUndo)
            assertEquals(asset, read(doc.encode()))
            assertTrue(doc.history.undo())
            assertFalse(doc.history.canUndo)
            assertEquals(32.0, doc.previewSpace!!.position.x)
            doc.preview(second)
            doc.commit(second.key, preserveWorld = false)
            assertNull(doc.trial)
            val moved = read(doc.encode())
            assertEquals(asset.animation, moved.animation)
            assertEquals(second.key, moved.placement.reference)
            launch(moved).use { run ->
                run.seek(0f)
                val point = run.root.child("prop")!!.worldPosition()
                assertEquals(-80.0, point.x, 0.001)
                assertEquals(17.0, point.z, 0.001)
            }
            assertTrue(doc.history.undo())
            assertFalse(doc.isModified)
            assertEquals(asset, read(doc.encode()))
            assertTrue(doc.history.redo())
            assertEquals(moved, read(doc.encode()))
        }
    }

    @Test
    fun `returning to the map needs confirmation and an invalid source can be repaired`() {
        val bytes = CutsceneStorage.encode(asset)
        CutsceneSceneDocument(path, asset, bytes).use { doc ->
            doc.refresh(location)
            doc.previewMap()
            assertNull(doc.shown.reference)
            assertFalse(doc.isModified)
            assertFalse(doc.history.canUndo)
            doc.commit(null, preserveWorld = true)
            assertEquals(first.pose, read(doc.encode()).placement.offset)
            assertTrue(doc.history.undo())
            doc.refresh(location.copy(invalid = setOf(first.key.uuid)))
            assertNull(doc.previewSpace)
            assertEquals(PlacementProblem.INCOMPATIBLE, doc.placement.resolve(doc.location).problem)
            doc.preview(second)
            doc.commit(second.key, preserveWorld = true)
            assertEquals(start, doc.placement)
            doc.commit(second.key, preserveWorld = false)
            assertEquals(second.key, doc.placement.reference)
            assertTrue(doc.history.undo())
            assertEquals(asset, read(doc.encode()))
        }
    }

    @Test
    fun `rebasing preserves the entire path including nonlinear segments and does not change handles`() {
        val rebased = asset.copy(placement = start.changeBase(location, second, preserveWorld = true))
        val saved = read(CutsceneStorage.encode(rebased))
        assertEquals(curve, saved.animation.nodes.single().curves.single())
        launch(asset).use { before ->
            launch(saved).use { after ->
                for (i in 0..40) {
                    val time = i / 40f
                    before.seek(time)
                    after.seek(time)
                    val a = before.root.child("prop")!!.worldPosition()
                    val b = after.root.child("prop")!!.worldPosition()
                    assertEquals(a.x, b.x, 0.0001)
                    assertEquals(a.y, b.y, 0.0001)
                    assertEquals(a.z, b.z, 0.0001)
                }
            }
        }
    }

    @Test
    fun `an unloaded reference is never replaced by a namesake and a running scene keeps its start pose`() {
        val mutable = actors.toMutableMap()
        val world = CutsceneLocation(map, mutable)
        launch(asset, world).use { active ->
            mutable.remove(first.key.uuid)
            assertEquals(PlacementProblem.UNLOADED, start.resolve(world).problem)
            assertFailsWith<IllegalArgumentException> { launch(asset, world) }
            active.seek(1f)
            assertEquals(36.0, active.root.child("prop")!!.worldPosition().x, 0.0001)
            mutable[first.key.uuid] = first.copy(key = first.key.copy(kind = LandmarkKind.NPC))
            assertEquals(PlacementProblem.INCOMPATIBLE, start.resolve(world).problem)
            assertEquals(PlacementProblem.WRONG_DIMENSION, start.resolve(world.copy(dimension = "test:other")).problem)
            assertEquals(PlacementProblem.NO_WORLD, start.resolve(null).problem)
        }
    }

    @Test
    fun `host and root rotations compose once and a detached map retains the frame`() {
        val host = SceneWorldSpace(Vector3d(20_000_000.0, 2.0, 4.0), QuatF((-90f).deg, Vec3f.Y_AXIS))
        val root = CutsceneLandmarks.fromRoot(host, Vec3f(2f, 0f, 0.25f), QuatF(90f.deg, Vec3f.Y_AXIS))
        assertEquals(19_999_999.75, root.x, 0.000001)
        assertEquals(6.0, root.z, 0.000001)
        assertEquals(1f, root.rotation.w, 0.0001f)
        val detached = start.changeBase(location, null, preserveWorld = true)
        assertNull(detached.reference)
        assertEquals(first.pose, detached.resolve(location.copy(landmarks = emptyMap())).basis)
    }
}
