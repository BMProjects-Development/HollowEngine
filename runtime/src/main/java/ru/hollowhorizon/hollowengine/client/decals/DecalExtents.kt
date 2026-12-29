package ru.hollowhorizon.hollowengine.client.decals

import net.minecraft.client.Minecraft
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.CollisionContext
import org.joml.Matrix4f
import org.joml.Vector3f
import org.joml.Vector4fc
import ru.hollowhorizon.hollowengine.client.textures.SceneTextures
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import kotlin.math.abs

/** How big a decal is as it is drawn: its own sizes, with the picture's proportions and the reach to a surface filled in. */
class DecalExtent(val width: Float, val length: Float, val reach: Float) {
    val isValid: Boolean
        get() = width.isFinite() && width > 0f && length.isFinite() && length > 0f && reach.isFinite() && reach > 0f
}

/**
 * Where a decal that reaches the surface below finds it: the surface along a ray, in the space the decal is placed
 * in.
 */
interface DecalGround {
    /** How far along [direction], a unit vector, the first surface from [origin] is; null when the ray meets none. */
    fun distance(origin: Vector3f, direction: Vector3f): Float?

    /** How many units of placement space make a block along [direction] from [origin]. */
    fun unitsPerBlock(origin: Vector3f, direction: Vector3f): Float

    /** The level the camera is in, placements being camera-relative from [camera]. */
    class World(val camera: Vec3) : DecalGround {
        override fun distance(origin: Vector3f, direction: Vector3f): Float? {
            val level = Minecraft.getInstance()?.level ?: return null
            val from = camera.add(origin.x.toDouble(), origin.y.toDouble(), origin.z.toDouble())
            val to = from.add(direction.x * SEARCH.toDouble(), direction.y * SEARCH.toDouble(), direction.z * SEARCH.toDouble())
            val hit = level.clip(ClipContext(from, to, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, CollisionContext.empty()))
            return if (hit.type == HitResult.Type.MISS) null else hit.location.distanceTo(from).toFloat()
        }

        override fun unitsPerBlock(origin: Vector3f, direction: Vector3f) = 1f
    }

    /** A floor at height zero of the space [toFloor] takes placements to, as previews have under what they show. */
    class Floor(private val toFloor: Matrix4f = Matrix4f()) : DecalGround {
        override fun distance(origin: Vector3f, direction: Vector3f): Float? {
            val start = toFloor.transformPosition(Vector3f(origin))
            val along = toFloor.transformDirection(Vector3f(direction))
            if (start.y < 0f || along.y >= 0f) return null
            return start.y / -along.y
        }

        override fun unitsPerBlock(origin: Vector3f, direction: Vector3f) =
            1f / toFloor.transformDirection(Vector3f(direction)).length().coerceAtLeast(1e-6f)
    }

    companion object {
        /** How far a decal looks for the surface below, in blocks, and how far past it it reaches. */
        const val SEARCH = 16f
        const val PAST_SURFACE = 0.5f

        fun world(camera: Vec3) = World(camera)

        fun floor(toFloor: Matrix4f = Matrix4f()) = Floor(toFloor)
    }
}

/** Fills in what a decal leaves to its picture and to the surfaces below. */
object DecalExtents {
    /** What a decal reaches when it looks for a surface and finds none, in blocks. */
    private const val FALLBACK_REACH = 1f

    /** How many rays across the decal look for the surface it reaches, each way. */
    private const val RAYS = 3

    internal fun length(owner: SceneObject, spec: Decal): Float {
        spec.length?.let { return it }
        val (w, h) = SceneTextures.size(owner, spec.material) ?: return spec.width
        return if (w > 0 && h > 0) spec.width * h / w else spec.width
    }

    /** A flipbook cell can have a different aspect ratio than its sheet. */
    internal fun cellLength(spec: Decal, length: Float, uv: Vector4fc?): Float =
        if (spec.length == null && uv != null) length * abs(uv.w() / uv.z()) else length

    /** Length and reach are measured in the decal's local space. */
    fun of(owner: SceneObject, spec: Decal, placement: Matrix4f, ground: DecalGround?): DecalExtent =
        of(spec, placement, ground, length(owner, spec))

    internal fun of(spec: Decal, placement: Matrix4f, ground: DecalGround?, length: Float): DecalExtent {
        val width = spec.width
        val reach = spec.reach ?: autoReach(placement, width, length, ground)
        return DecalExtent(width, length, reach)
    }

    /** Parallel rays start on the source face. Their distances are already measured along the projection axis. */
    private fun autoReach(placement: Matrix4f, width: Float, length: Float, ground: DecalGround?): Float {
        if (!width.isFinite() || width <= 0f || !length.isFinite() || length <= 0f || !placement.isFinite) return 0f
        val down = placement.transformDirection(Vector3f(0f, -1f, 0f))
        val scale = down.length()
        if (scale <= 1e-6f) return FALLBACK_REACH
        down.div(scale)
        val origin = placement.getTranslation(Vector3f())
        val blocks = ground?.unitsPerBlock(origin, down) ?: return FALLBACK_REACH / scale
        val start = Vector3f()
        var deepest = -1f
        for (column in 0 until RAYS) for (row in 0 until RAYS) {
            val x = column.toFloat() / (RAYS - 1) - 0.5f
            val z = row.toFloat() / (RAYS - 1) - 0.5f
            placement.transformPosition(start.set(x * width, 0f, z * length))
            val distance = ground.distance(start, down) ?: continue
            deepest = maxOf(deepest, distance)
        }
        if (deepest < 0f) return FALLBACK_REACH * blocks / scale
        return (deepest + DecalGround.PAST_SURFACE * blocks) / scale
    }
}
