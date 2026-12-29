package ru.hollowhorizon.hollowengine.client.render.spatial

import net.minecraft.core.SectionPos
import org.joml.FrustumIntersection
import org.joml.Matrix3d
import org.joml.Quaterniond
import org.joml.Vector3d
import org.joml.Vector3dc
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldSpace
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import kotlin.math.abs
import kotlin.math.floor

/**
 * Broad phase over occupied sections. An item lives only in the section of its center.
 * The center is scene-local. Radii default to world blocks, with an optional conversion per query.
 */
internal class SpatialIndex<T : Any> {
    private data class Key(val x: Int, val y: Int, val z: Int)

    private class Cell<T>(val key: Key) {
        val members = linkedMapOf<T, Float>()
        private var largest = 0f

        fun add(value: T, radius: Float) {
            members[value] = radius
            if (radius > largest) largest = radius
        }

        fun remove(value: T) {
            if (members.remove(value) == largest) largest = Float.NaN
        }

        fun radius(): Float {
            if (largest.isNaN()) largest = members.values.max()
            return largest
        }
    }

    private val cells = linkedMapOf<Key, Cell<T>>()
    private val membership = HashMap<T, Cell<T>>()
    private val rotation = Quaterniond()
    private val basis = Matrix3d()
    private val center = Vector3d()

    /** Move or resize an item. A non-finite center or invalid range removes the old bounds. */
    fun place(value: T, position: Vec3f, radius: Float) {
        remove(value)
        if (!radius.isFinite() || radius < 0f ||
            !position.x.isFinite() || !position.y.isFinite() || !position.z.isFinite()) return

        val key = Key(section(position.x), section(position.y), section(position.z))
        val cell = cells.getOrPut(key) { Cell(key) }
        cell.add(value, radius)
        membership[value] = cell
    }

    fun remove(value: T) {
        val cell = membership.remove(value) ?: return
        cell.remove(value)
        if (cell.members.isEmpty()) cells.remove(cell.key)
    }

    fun clear() {
        membership.clear()
        cells.clear()
    }

    /** Test in camera-relative space. Moving, rotating or scaling the host does not reindex the scene. */
    fun forEachCandidate(
        space: SceneWorldSpace, eye: Vector3dc, frustum: FrustumIntersection, visit: (T) -> Unit,
    ) = forEachCandidate(space, eye, frustum, 1f, 0f, visit)

    /** Convert the indexed radius to blocks and include any additional world-space reach. */
    fun forEachCandidate(
        space: SceneWorldSpace, eye: Vector3dc, frustum: FrustumIntersection,
        radiusScale: Float, padding: Float, visit: (T) -> Unit,
    ) {
        if (cells.isEmpty()) return
        val q = space.rotation
        rotation.set(q.x.toDouble(), q.y.toDouble(), q.z.toDouble(), q.w.toDouble()).normalize()
        val scale = space.scale
        basis.rotation(rotation).scale(scale.x.toDouble(), scale.y.toDouble(), scale.z.toDouble())
        val half = SectionPos.SECTION_SIZE * 0.5
        val dx = (abs(basis.m00()) + abs(basis.m10()) + abs(basis.m20())) * half
        val dy = (abs(basis.m01()) + abs(basis.m11()) + abs(basis.m21())) * half
        val dz = (abs(basis.m02()) + abs(basis.m12()) + abs(basis.m22())) * half
        val x = space.position.x - eye.x()
        val y = space.position.y - eye.y()
        val z = space.position.z - eye.z()
        for (cell in cells.values) {
            val key = cell.key
            center.set(origin(key.x) + half, origin(key.y) + half, origin(key.z) + half)
            basis.transform(center).add(x, y, z)
            val r = cell.radius() * radiusScale + padding
            if (frustum.testAab(
                    (center.x - dx - r).toFloat(), (center.y - dy - r).toFloat(), (center.z - dz - r).toFloat(),
                    (center.x + dx + r).toFloat(), (center.y + dy + r).toFloat(), (center.z + dz + r).toFloat(),
                )) {
                for (value in cell.members.keys) visit(value)
            }
        }
    }

    private fun section(value: Float): Int = floor(value / SectionPos.SECTION_SIZE).toInt()
    private fun origin(section: Int): Double = section.toDouble() * SectionPos.SECTION_SIZE
}
