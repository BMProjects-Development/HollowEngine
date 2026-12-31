package ru.hollowhorizon.hollowengine.client.render.lighting.shadow

import it.unimi.dsi.fastutil.longs.LongArrayList
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.culling.Frustum
import net.minecraft.core.SectionPos
import net.minecraft.world.phys.Vec3
import org.joml.FrustumIntersection
import org.joml.Matrix4f
import org.joml.Vector3dc
import org.joml.Vector3f
import org.joml.Vector3fc
import ru.hollowhorizon.hollowengine.bridge.client.WorldPreviewTargets
import ru.hollowhorizon.hollowengine.common.network.CAMERA_CHUNK_RADIUS
import kotlin.math.*

/** A light projection uses light-relative coordinates, including when sampling from another camera. */
internal class ShadowFace(
    val origin: Vec3,
    val range: Float,
    val view: Matrix4f,
    val projection: Matrix4f,
) {
    val matrix = Matrix4f(projection).mul(view)
    val frustum = Frustum(view, projection).apply { prepare(origin.x, origin.y, origin.z) }
    private val planes = FrustumIntersection(matrix)
    val sections = LongArrayList()
    var dirty = true
    var animated = false
    var containsDynamic = false
    var base: ShadowTile? = null
    var live: ShadowTile? = null
    val tile get() = live ?: base

    fun bind() = checkNotNull(tile).bind()

    fun include(section: Long, x: Float, y: Float, z: Float): Boolean {
        val width = SectionPos.SECTION_SIZE.toFloat()
        if (!planes.testAab(x, y, z, x + width, y + width, z + width)) return false
        sections.add(section)
        dirty = true
        return true
    }

    fun retain(window: ShadowWindow, removed: (Long) -> Unit) {
        val keys = sections.elements()
        var kept = 0
        for (i in 0 until sections.size) {
            val key = keys[i]
            if (key in window) keys[kept++] = key else removed(key)
        }
        if (kept == sections.size) return
        sections.removeElements(kept, sections.size)
        dirty = true
    }
}

/** A half-open box of section coordinates. The light may be much wider than the loaded world. */
internal data class ShadowWindow private constructor(
    val minX: Int, val maxX: Int, val minY: Int, val maxY: Int, val minZ: Int, val maxZ: Int,
) {
    operator fun contains(key: Long): Boolean =
        SectionPos.x(key) in minX until maxX && SectionPos.z(key) in minZ until maxZ && SectionPos.y(key) in minY until maxY

    fun clip(origin: Vec3, range: Float): ShadowWindow {
        if (range <= 0f || !range.isFinite() || this === EMPTY) return EMPTY
        val x0 = max(minX, lower(origin.x - range))
        val x1 = min(maxX, upper(origin.x + range))
        val y0 = max(minY, lower(origin.y - range))
        val y1 = min(maxY, upper(origin.y + range))
        val z0 = max(minZ, lower(origin.z - range))
        val z1 = min(maxZ, upper(origin.z + range))
        if (x1 <= x0 || y1 <= y0 || z1 <= z0) return EMPTY
        if (minX == x0 && maxX == x1 && minY == y0 && maxY == y1 && minZ == z0 && maxZ == z1) return this
        return ShadowWindow(x0, x1, y0, y1, z0, z1)
    }

    companion object {
        val EMPTY = ShadowWindow(0, 0, 0, 0, 0, 0)

        fun forView(level: ClientLevel, eye: Vector3dc): ShadowWindow {
            val distance = Minecraft.getInstance().options.effectiveRenderDistance
            val radius = if (WorldPreviewTargets.active()?.terrain() == null) distance else min(distance, CAMERA_CHUNK_RADIUS)
            return around(eye.x(), eye.z(), radius, level.minSection, level.maxSection)
        }

        fun around(x: Double, z: Double, distance: Int, minSection: Int, maxSection: Int): ShadowWindow {
            val cx = lower(x)
            val cz = lower(z)
            return ShadowWindow(cx - distance, cx + distance + 1, minSection, maxSection, cz - distance, cz + distance + 1)
        }

        // Divide before converting to Int so a large negative bound cannot wrap around in floorToInt.
        private fun lower(block: Double) = floor(block / SectionPos.SECTION_SIZE).toInt()
        private fun upper(block: Double) = ceil(block / SectionPos.SECTION_SIZE).toInt()
    }
}

/** Cube order matches the dominant-axis selection in local_lights.glsl. */
internal object ShadowGeometry {
    private val axes = arrayOf(
        Vector3f(1f, 0f, 0f), Vector3f(-1f, 0f, 0f),
        Vector3f(0f, 1f, 0f), Vector3f(0f, -1f, 0f),
        Vector3f(0f, 0f, 1f), Vector3f(0f, 0f, -1f),
    )

    fun cube(outerCos: Float) = outerCos < cos(Math.toRadians(80.0)).toFloat()

    fun project(origin: Vec3, range: Float, direction: Vector3fc, outerCos: Float, size: Int): Array<ShadowFace> {
        val cube = cube(outerCos)
        val fov = if (cube) PI.toFloat() / 2f else 2f * acos(outerCos.coerceAtMost(0.99999994f))
        val near = min(0.025f, range * 0.01f)
        val coverage = (size - 6f) / size
        val projection = Matrix4f().perspective(fov, 1f, near, range).scale(coverage, coverage, 1f)
        return Array(if (cube) axes.size else 1) { index ->
            val axis = if (cube) axes[index] else direction
            val up = if (abs(axis.y()) > 0.999f) axes[4] else axes[2]
            ShadowFace(origin, range, Matrix4f().lookAlong(axis, up), projection)
        }
    }

    /** Enumerate only newly covered sections, including those outside the camera frustum. */
    fun sections(
        origin: Vec3, range: Float, window: ShadowWindow, previous: ShadowWindow = ShadowWindow.EMPTY,
        visit: (Long, Float, Float, Float) -> Unit,
    ) {
        val bounds = window.clip(origin, range)
        columns(origin, range, bounds, previous) { x, z, left, front, remaining, oldColumn ->
            for (y in bounds.minY until bounds.maxY) {
                if (oldColumn && y in previous.minY until previous.maxY) continue
                val bottom = SectionPos.sectionToBlockCoord(y) - origin.y
                if (distanceSquared(bottom) >= remaining) continue
                visit(SectionPos.asLong(x, y, z), left.toFloat(), bottom.toFloat(), front.toFloat())
            }
        }
    }

    /** A column enters the query only if the clipped height interval intersects the sphere. */
    inline fun columns(
        origin: Vec3, range: Float, bounds: ShadowWindow, previous: ShadowWindow = ShadowWindow.EMPTY,
        visit: (x: Int, z: Int, left: Double, front: Double, remaining: Double, oldColumn: Boolean) -> Unit,
    ) {
        if (bounds == previous || bounds === ShadowWindow.EMPTY) return
        val includesHeight = previous.minY <= bounds.minY && previous.maxY >= bounds.maxY
        val radius2 = range.toDouble() * range
        val bottom = SectionPos.sectionToBlockCoord(bounds.minY) - origin.y
        val top = SectionPos.sectionToBlockCoord(bounds.maxY) - origin.y
        val dy = max(max(bottom, -top), 0.0)
        for (x in bounds.minX until bounds.maxX) {
            val left = SectionPos.sectionToBlockCoord(x) - origin.x
            val dx2 = distanceSquared(left)
            if (dx2 >= radius2) continue
            for (z in bounds.minZ until bounds.maxZ) {
                val oldColumn = x in previous.minX until previous.maxX && z in previous.minZ until previous.maxZ
                if (oldColumn && includesHeight) continue
                val front = SectionPos.sectionToBlockCoord(z) - origin.z
                val remaining = radius2 - (dx2 + distanceSquared(front))
                if (remaining > dy * dy) visit(x, z, left, front, remaining, oldColumn)
            }
        }
    }

    private fun distanceSquared(minimum: Double): Double {
        val distance = max(max(minimum, -minimum - SectionPos.SECTION_SIZE), 0.0)
        return distance * distance
    }
}
