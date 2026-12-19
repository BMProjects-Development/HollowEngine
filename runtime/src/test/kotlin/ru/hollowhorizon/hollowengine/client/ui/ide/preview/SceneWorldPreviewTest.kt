package ru.hollowhorizon.hollowengine.client.ui.ide.preview

import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.client.ui.widgets.SceneViewportState
import ru.hollowhorizon.hollowengine.client.utils.math.rotateBy
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldSpace
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.deg
import kotlin.test.*

class SceneWorldPreviewTest {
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
