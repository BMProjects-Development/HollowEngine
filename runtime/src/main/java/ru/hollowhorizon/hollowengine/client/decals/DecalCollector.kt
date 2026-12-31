package ru.hollowhorizon.hollowengine.client.decals

import net.minecraft.world.phys.Vec3
import org.joml.FrustumIntersection
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Vector3dc
import org.joml.Vector3f
import org.joml.Vector4f
import org.joml.Vector4fc
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.client.render.relativeTo
import ru.hollowhorizon.hollowengine.client.utils.math.copyTo
import ru.hollowhorizon.hollowengine.client.vfx.SceneVfxEffects
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDecalNode
import ru.hollowhorizon.hollowengine.client.vfx.vfxEffects
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.*
import kotlin.math.abs
import kotlin.math.sin

/** [cube] maps the unit cube to camera-relative space. [tint] contains particle RGBA only. */
internal class SceneDecal(
    val owner: SceneObject,
    val spec: Decal,
    val cube: Matrix4f,
    val tint: Vector4f,
    val angleCos: Float,
    val uv: Vector4fc? = null,
)

/** The complementary angle makes a perpendicular surface compare exactly against zero. */
internal val Decal.angleCos: Float
    get() = angleLimit?.takeIf(Float::isFinite)?.let {
        sin(Math.toRadians(90.0 - it.coerceIn(0f, 180f))).toFloat()
    } ?: -1f

internal val decalOrder = compareBy<Decal> { it.priority }.thenBy { it.componentId }
    .thenBy { (it.clientRuntime as? VfxDecalNode)?.key }

/** One view, after posing. A decal may reach the frustum while its owner is outside it. */
internal class DecalCollector(
    private val eye: Vector3dc, private val view: Matrix4fc, projection: Matrix4fc,
) {
    private val frustum = FrustumIntersection(Matrix4f(projection).mul(view))
    private val world = DecalGround.world(Vec3(eye.x(), eye.y(), eye.z()))
    private val decals = ArrayList<SceneDecal>()
    private val scenes = HashSet<Scene>()
    private val placement = Matrix4f()
    private val cube = Matrix4f()

    fun collect(scene: Scene, space: SceneWorldSpace, scope: LocalSceneScope? = null) {
        if (scene.context.side != LogicalSide.CLIENT || scene.isClosed || !scenes.add(scene)) return
        val base = space.relativeTo(Matrix4f(), eye.x(), eye.y(), eye.z())
        val ground = if (scope == null) world else DecalGround.floor(Matrix4f().translation(0f, eye.y().toFloat(), 0f))
        scene.forEachVisibleDecal(space, eye, frustum, scope) { owner, spec, length ->
            owner.worldTransform.copyTo(placement).mulLocal(base)
            add(owner, spec, placement, ground, length, null)
        }
        val effects = if (scope == null) scene.vfxEffects else scope.extensionOrNull(SceneVfxEffects::class)
        if (effects == null || !effects.hasDraws) return
        for (emitter in effects.emitters) {
            if (emitter.decalBranches.isEmpty() || emitter.particles.count == 0 ||
                !emitter.isNodeActive || emitter.owner.spatialScope !== scope) continue
            emitter.simToRender.copyTo(placement).mulLocal(base)
            for (branch in emitter.decalBranches) {
                val spec = branch.spec
                if (!spec.hasMaterial) continue
                val length = DecalExtents.length(branch.owner, spec)
                branch.forEachParticle(placement, view) { _, matrix, color, uv ->
                    add(branch.owner, spec, matrix, ground, DecalExtents.cellLength(spec, length, uv), color, uv)
                }
            }
        }
    }

    private fun add(
        owner: SceneObject, spec: Decal, matrix: Matrix4f, ground: DecalGround,
        length: Float, color: Vector4fc?, uv: Vector4fc? = null,
    ) {
        val width = spec.width
        if (!width.isFinite() || width <= 0f || !length.isFinite() || length <= 0f || !matrix.isFinite) return
        if (matrix.determinant3x3() == 0f) return
        if (spec.reach == null && ground === world) {
            val scale = Vector3f.length(matrix.m10(), matrix.m11(), matrix.m12())
            if (scale <= 0f) return
            val depth = (DecalGround.SEARCH + DecalGround.PAST_SURFACE) / scale
            DecalShapes.unitCube(DecalExtent(width, length, depth), cube).mulLocal(matrix)
            if (!visible()) return
        }
        val extent = DecalExtents.of(spec, matrix, ground, length)
        if (!extent.reach.isFinite() || extent.reach <= 0f) return
        DecalShapes.unitCube(extent, cube).mulLocal(matrix)
        if (!cube.isFinite || !visible()) return
        if (ground === world && color == null && WorldViews.current === WorldViews.primary) {
            (spec.clientRuntime as? VfxDecalNode)?.worldExtent = extent
        }
        val tint = if (color == null) Vector4f(1f) else Vector4f(color)
        decals += SceneDecal(owner, spec, Matrix4f(cube), tint, spec.angleCos, uv)
    }

    private fun visible(): Boolean {
        val x = cube.m30()
        val y = cube.m31()
        val z = cube.m32()
        val dx = abs(cube.m00()) + abs(cube.m10()) + abs(cube.m20())
        val dy = abs(cube.m01()) + abs(cube.m11()) + abs(cube.m21())
        val dz = abs(cube.m02()) + abs(cube.m12()) + abs(cube.m22())
        return frustum.testAab(x - dx, y - dy, z - dz, x + dx, y + dy, z + dz)
    }

    fun finish(): List<SceneDecal> {
        decals.sortWith { a, b -> decalOrder.compare(a.spec, b.spec) }
        return decals
    }
}
