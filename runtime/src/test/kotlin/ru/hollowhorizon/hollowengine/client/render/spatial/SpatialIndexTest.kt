package ru.hollowhorizon.hollowengine.client.render.spatial

import org.joml.FrustumIntersection
import org.joml.Matrix4f
import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldSpace
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.deg
import kotlin.random.Random
import kotlin.test.*

class SpatialIndexTest {
    @Test
    fun occupiedSectionsStayConservativeUnderRotatedScaledAndTranslatedHosts() {
        val random = Random(53)
        val index = SpatialIndex<Int>()
        val samples = List(2_000) { id ->
            val position = Vec3f(random.nextFloat() * 200f - 100f, random.nextFloat() * 100f - 50f,
                random.nextFloat() * 200f - 100f)
            val radius = random.nextFloat() * 6f
            index.place(id, position, radius)
            position to radius
        }
        val eye = Vector3d(20_000_000.75, 96.0, -23_000_000.375)
        val frustum = FrustumIntersection(Matrix4f().perspective(1f, 1.5f, 0.1f, 90f))
        for (scale in listOf(Vec3f.ONES, Vec3f(-1.25f, 0.25f, 2f), Vec3f(1f, 0f, 0.75f))) {
            val space = SceneWorldSpace(Vector3d(eye).add(-15.375, 4.25, 30.0), QuatF.rotation(48f.deg, Vec3f.Y_AXIS), scale)
            val candidates = mutableSetOf<Int>()
            index.forEachCandidate(space, eye, frustum) { assertTrue(candidates.add(it)) }
            assertTrue(candidates.size in 1 until samples.size)
            val world = Vector3d()
            for ((id, sample) in samples.withIndex()) {
                val (position, radius) = sample
                space.toWorld(position, world).sub(eye)
                if (frustum.testSphere(world.x.toFloat(), world.y.toFloat(), world.z.toFloat(), radius)) {
                    assertTrue(id in candidates, "Missed sphere $id at $world, radius $radius, scale $scale")
                }
            }
        }
    }

    @Test
    fun movingOrShrinkingTheLargestSphereRestoresSectionCulling() {
        val index = SpatialIndex<String>()
        val origin = Vector3d()
        val frustum = FrustumIntersection(Matrix4f())
        fun candidates() = buildSet {
            index.forEachCandidate(SceneWorldSpace.IDENTITY, origin, frustum) { add(it) }
        }

        val far = Vec3f(-34f, 0f, 0f)
        index.place("small", far, 2f)
        index.place("wide", far, 35f)
        assertEquals(setOf("small", "wide"), candidates())
        index.place("wide", far, 3f)
        assertTrue(candidates().isEmpty())
        index.place("wide", Vec3f.ZERO, 4f)
        assertEquals(setOf("wide"), candidates())
        index.place("wide", Vec3f.ZERO, Float.NaN)
        assertTrue(candidates().isEmpty())
    }
}
