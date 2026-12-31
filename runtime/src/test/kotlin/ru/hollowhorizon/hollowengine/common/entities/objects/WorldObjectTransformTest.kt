package ru.hollowhorizon.hollowengine.common.entities.objects

import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.common.attachments.editor.ObjectPlacement
import ru.hollowhorizon.hollowengine.common.utils.math.*
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals

class WorldObjectTransformTest {
    private val anchor = Vector3d(20_000_000.125, 32.25, -16_000_000.25)
    private val local = TrsTransformF().setCompositionOf(
        Vec3f(2f, 0.5f, 0f), eulerRotationXyz(Vec3f(23f, -39f, 4f)), Vec3f(2f, 3f, 1f),
    )
    private val host = QuatF.rotation(90f.deg, Vec3f.Y_AXIS)
    private val original = WorldObjectTransform(anchor, local, host)

    @Test
    fun inspectorShowsWorldPivotAndCombinedRotation() {
        val fields = ObjectPlacement.from(original)
        assertEquals(anchor.x, fields.position.x, 1e-6)
        assertEquals(anchor.y + 0.5, fields.position.y, 1e-6)
        assertEquals(anchor.z - 2.0, fields.position.z, 1e-6)
        assertRotation(host * local.rotation, eulerRotationXyz(fields.rotation))
        val unchanged = fields.resolve(original)
        assertEquals(anchor, unchanged.position)
        assertEquals(host, unchanged.orientation)
        assertEquals(local.scale, unchanged.localTransform.scale)
    }

    @Test
    fun inspectorAndGizmoRoundTripWithoutCompoundingRotationOrLosingThePivot() {
        val pose = ObjectPlacement.from(original).copy(
            rotation = Vec3f(35f, 90f, -20f), scale = Vec3f(-3f, 1.5f, 0.25f),
        )
        val edited = pose.resolve(original)
        assertEquals(local.translation, edited.localTransform.translation)
        assertEquals(local.rotation, edited.localTransform.rotation)
        assertEquals(pose.position, ObjectPlacement.from(edited).position)
        assertRotation(eulerRotationXyz(pose.rotation), edited.worldRotation)
        assertEquals(pose.scale, edited.localTransform.scale)

        val target = Vector3d(12.125, 23.625, -511.25)
        val rotation = eulerRotationXyz(Vec3f(-11f, 20f, 133f))
        val moved = edited.withWorldPose(target, rotation)
        val shown = ObjectPlacement.from(moved)
        assertEquals(Vec3d(target.x, target.y, target.z), shown.position)
        assertRotation(rotation, eulerRotationXyz(shown.rotation))
        assertEquals(pose.scale, shown.scale)
        assertEquals(local.translation, moved.localTransform.translation)
        assertEquals(local.rotation, moved.localTransform.rotation)
    }

    private fun assertRotation(expected: QuatF, actual: QuatF) {
        assertEquals(1f, abs(expected.dot(actual)), 1e-5f)
    }
}
