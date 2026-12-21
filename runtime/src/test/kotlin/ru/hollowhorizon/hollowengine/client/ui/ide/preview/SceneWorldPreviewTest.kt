package ru.hollowhorizon.hollowengine.client.ui.ide.preview

import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Vector3d
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.widgets.OrbitPointer
import ru.hollowhorizon.hollowengine.client.ui.widgets.SceneViewportState
import ru.hollowhorizon.hollowengine.client.utils.math.rotateBy
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldSpace
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.deg
import java.util.UUID
import kotlin.test.*

class SceneWorldPreviewTest {
    @Test
    fun `pipette clips both live and animated actors at the block and selects the nearest visible pose`() {
        val space = SceneWorldSpace(Vector3d(20.0, 62.0, 30.0), QuatF(90f.deg, Vec3f.Y_AXIS), Vec3f(2f, 1f, 2f))
        val from = Vec3(20.0, 62.0, 30.0)
        val to = from.add(20.0, 0.0, 0.0)
        val block = from.add(8.0, 0.0, 0.0)
        val body = UUID.randomUUID()
        val actor = UUID.randomUUID()
        for (includeSurface in listOf(false, true)) {
            val ray = WorldPickRay(space, from, to, block, includeSurface)
            ray.body(body, AABB(29.0, 61.0, 29.0, 30.0, 63.0, 31.0))
            ray.preview(actor, AABB(-1.0, -1.0, 5.0, 1.0, 1.0, 6.0))
            if (includeSurface) assertEquals(block, assertIs<WorldPick.Surface>(ray.closest).point)
            else assertNull(ray.closest)
            ray.preview(actor, AABB(-1.0, -1.0, 2.0, 1.0, 1.0, 3.0))
            ray.body(body, AABB(25.0, 61.0, 29.0, 26.0, 63.0, 31.0))
            assertEquals(actor, assertIs<WorldPick.Actor>(ray.closest).id)
            ray.body(body, AABB(23.0, 61.0, 29.0, 24.0, 63.0, 31.0))
            assertEquals(body, assertIs<WorldPick.Actor>(ray.closest).id)
        }
    }

    @Test
    fun `pointer navigation uses the nearest visible actor even when the orbit is high above it`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val stage = scene.create("stage")
            fun actor(name: String, z: Float) = stage.create(name).apply {
                localTransform.translate(4f, -60f, z)
                attachLocal(Mesh())
            }
            actor("far", -20f)
            actor("near", 1.5f)
            actor("hidden", 20f).enabled = false
            val camera = SceneViewportState(initialYaw = 0f, initialPitch = 0f, initialTargetY = -60f, initialDistance = 70f)
            camera.targetX = 4f
            val rect = UiRect(80f, 20f, 640f, 360f)
            val pointer = camera.worldPointer(rect, 400f, 200f, stage)
            assertEquals(68.5f, assertNotNull(pointer.depth), 0.001f)
            assertNull(camera.worldPointer(rect, 120f, 130f, stage).depth)
            val before = camera.cameraBasis().eye
            camera.zoomWorld(-1f, pointer)
            assertEquals(before, camera.cameraBasis().eye)
            assertEquals(68.5f, camera.distance, 0.001f)
        }
    }

    @Test
    fun `dragging a subject tracks the pointer at different depths and panel heights`() {
        val camera = SceneViewportState()
        val basis = camera.cameraBasis()
        for (height in listOf(180f, 690f)) for (depth in listOf(2f, 60f)) {
            val point = Vector3f(camera.cameraBasis().eye).fma(depth, basis.forward)
            camera.beginCameraDrag(height, depth)
            camera.pan(-43f, 17f)
            camera.pan(30f, -23f)
            val shown = assertNotNull(camera.project(camera.panelMatrix(800f, height), point))
            assertEquals(430f, shown.x, 0.003f)
            assertEquals(height / 2f - 23f, shown.y, 0.003f)
        }
    }

    @Test
    fun `world zoom keeps the pointer ray stable and keeps travelling beyond the orbit limits`() {
        val camera = SceneViewportState(initialYaw = 0f, initialPitch = 0f)
        val rect = UiRect(100f, 30f, 800f, 400f)
        val cursor = camera.worldPointer(rect, 620f, 180f, null)
        val subject = Vector3f(camera.cameraBasis().eye).fma(4f, cursor.offset).add(0f, 0f, -4f)
        var time = 0L
        fun scroll(delta: Float, steps: Int): Float {
            repeat(steps) { camera.zoomWorld(delta, cursor) }
            repeat(80) { camera.advanceCamera(time.also { time += 16_666_667L }) }
            return camera.cameraBasis().eye.z
        }
        scroll(-1f, 3)
        val shown = assertNotNull(camera.project(camera.panelMatrix(rect.width, rect.height), subject))
        assertEquals(520f, shown.x, 0.002f)
        assertEquals(150f, shown.y, 0.002f)
        val near = scroll(-1f, 60)
        assertTrue(scroll(-1f, 1) < near)
        val far = scroll(1f, 90)
        assertTrue(far > 60f)
        assertTrue(scroll(1f, 1) > far)
        assertTrue(scroll(-1f, 2) < far)
    }

    @Test
    fun `terrain under an off-center cursor sets forward depth even in a rotated stage`() {
        val space = SceneWorldSpace(Vector3d(22_000_000.0, 60.0, 3.0), QuatF(90f.deg, Vec3f.Y_AXIS))
        val eye = Vector3f(0f, 4f, 0f)
        val ray = Vector3f(0.5f, -0.5f, -1f)
        val depth = space.rayDepth(eye, ray, 128.0) { from, to ->
            assertEquals(64.0, from.y, 1e-6)
            assertEquals(128.0, from.x - to.x, 1e-6)
            assertTrue(from.distanceTo(to) > 128.0)
            val hit = from.lerp(to, (from.y - 60.0) / (from.y - to.y))
            assertEquals(21_999_992.0, hit.x, 1e-5)
            hit
        }
        assertEquals(8f, assertNotNull(depth), 0.0001f)
        assertNull(space.rayDepth(eye, ray, 128.0) { _, _ -> null })
    }

    @Test
    fun `a high oblique view zooms to terrain past the camera chunk radius`() {
        val camera = SceneViewportState(initialPitch = 27.5f, initialTargetY = 183.5f, initialDistance = 4.25f)
        val basis = camera.cameraBasis()
        val terrain = SceneWorldSpace.IDENTITY.rayDepth(basis.eye, basis.forward, 640.0) { from, to ->
            val t = (from.y - 63.0) / (from.y - to.y)
            if (t in 0.0..1.0) from.lerp(to, t) else null
        }
        assertTrue(assertNotNull(terrain) > 250f)
        camera.zoomWorld(-1f, OrbitPointer(Vector3f(), terrain))
        repeat(80) { camera.advanceCamera(it * 16_666_667L) }
        val step = basis.eye.distance(camera.cameraBasis().eye)
        assertEquals(terrain / 11f, step, 0.001f)
    }

    @Test
    fun `a near hit retargets a running far zoom and reversal cancels unfinished travel`() {
        val camera = SceneViewportState(initialYaw = 0f, initialPitch = 0f)
        var time = 0L
        fun advance(frames: Int) = repeat(frames) { camera.advanceCamera(time.also { time += 16_666_667L }) }
        camera.zoomWorld(-1f, OrbitPointer(Vector3f(), 100f))
        advance(3)
        val eye = camera.cameraBasis().eye.z
        val near = OrbitPointer(Vector3f(), 2f)
        camera.zoomWorld(-1f, near)
        assertEquals(eye, camera.cameraBasis().eye.z, 0.0001f)
        advance(3)
        val closer = camera.cameraBasis().eye.z
        assertTrue(eye - closer in 0.01f..0.4f)
        camera.zoomWorld(1f, near)
        advance(80)
        assertEquals(closer + 0.2f, camera.cameraBasis().eye.z, 0.001f)
    }

    @Test
    fun `empty sky navigation stays local after prolonged zoom in either direction`() {
        val camera = SceneViewportState(initialYaw = 0f, initialPitch = 0f)
        val sky = OrbitPointer(Vector3f(), null)
        var time = 0L
        for (direction in listOf(1f, -1f)) {
            repeat(160) { camera.zoomWorld(direction, sky) }
            repeat(100) { camera.advanceCamera(time.also { time += 16_666_667L }) }
            val eye = camera.cameraBasis().eye.z
            val depth = sky.navigationDepth(camera.distance)
            camera.zoomWorld(direction, sky)
            repeat(100) { camera.advanceCamera(time.also { time += 16_666_667L }) }
            val travel = (camera.cameraBasis().eye.z - eye) * direction
            assertTrue(travel in 0.08f..1.7f, "travel = $travel")
            assertTrue(depth in 1f..16f)
        }
    }

    @Test
    fun `world camera follows the orbit eye and axes in the selected frame`() {
        val viewport = SceneViewportState(initialYaw = 33f, initialPitch = -17f)
        val basis = viewport.cameraBasis()
        val rotation = QuatF((-90f).deg, Vec3f.Y_AXIS) * QuatF(15f.deg, Vec3f.Z_AXIS)
        val pose = SceneWorldSpace(Vector3d(24.0, 6.0, 0.0), rotation).cameraPose(viewport.viewMatrix())
        fun assertVector(expected: Vec3f, actual: Vec3f) {
            assertEquals(expected.x, actual.x, 0.0001f)
            assertEquals(expected.y, actual.y, 0.0001f)
            assertEquals(expected.z, actual.z, 0.0001f)
        }
        val eye = Vec3f(basis.eye.x, basis.eye.y, basis.eye.z).rotateBy(rotation)
        assertVector(eye + Vec3f(24f, 6f, 0f), pose.position)
        assertVector(Vec3f(basis.forward.x, basis.forward.y, basis.forward.z).rotateBy(rotation), pose.direction(0f, 0f, -1f))
        assertVector(Vec3f(basis.up.x, basis.up.y, basis.up.z).rotateBy(rotation), pose.direction(0f, 1f, 0f))
    }
}
