package ru.hollowhorizon.hollowengine.common.utils.math

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals

class EulerXyzTest {
    @Test
    fun `a pure yaw stays on Y through both poles and multiple turns`() {
        for (direction in listOf(1f, -1f)) {
            var previous = Vec3f.ZERO
            for (step in 0..720) {
                val yaw = step * direction
                previous = eulerRotationXyz(Vec3f(0f, yaw, 0f)).eulerDegreesXyz(previous)
                assertEquals(0f, previous.x, 0.0001f)
                assertEquals(yaw, previous.y, 0.0001f)
                assertEquals(0f, previous.z, 0.0001f)
            }
        }
    }

    @Test
    fun `at a pole mixed rotations preserve the reference roll and round trip without a reference`() {
        for (y in listOf(-90f, 90f)) {
            val original = Vec3f(28f, y, -41f)
            val rotation = eulerRotationXyz(original)
            val corrected = rotation.eulerDegreesXyz(Vec3f(28f, y - 1f, -41f))
            assertEquals(original.x, corrected.x, 0.0001f)
            assertEquals(original.y, corrected.y, 0.0001f)
            assertEquals(original.z, corrected.z, 0.0001f)
            val restored = eulerRotationXyz(rotation.eulerDegreesXyz())
            assertEquals(1f, abs(rotation.dot(restored)), 0.00001f)
        }
    }
}
