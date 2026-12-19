package ru.hollowhorizon.hollowengine.client.ui.ide.preview

import org.joml.Vector3d
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.widgets.SceneViewportState
import ru.hollowhorizon.hollowengine.client.utils.math.rotateBy
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldSpace
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.deg
import kotlin.test.*

class SceneWorldPreviewTest {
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
