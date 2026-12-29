package ru.hollowhorizon.hollowengine.client.render.lighting

import org.joml.*
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.ShadowKey
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.ShadowRequest
import ru.hollowhorizon.hollowengine.common.config.LocalShadowQuality
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.*

/** Collect after posing, before geometry culling. An off-screen bone can still light visible surfaces. */
internal class SceneLightCollector(
    internal val eye: Vector3dc,
    internal val view: Matrix4fc,
    internal val projection: Matrix4fc,
    private val pool: MutableList<SceneLight> = ArrayList(),
    internal val shadowQuality: LocalShadowQuality = LocalShadowQuality.DEFAULT,
) {
    internal val shadowsEnabled get() = shadowQuality != LocalShadowQuality.OFF
    private val frustum = FrustumIntersection(Matrix4f(projection).mul(view))
    private val scenes = HashSet<Scene>()
    private val world = Vector3d()
    private val basis = Matrix3d()
    private val orientation = Quaterniond()
    var collectionNanos = 0L
        private set
    private val point = Vector3f()
    private val axis = Vector3f()
    private val rgb = Vector3f()
    private val scratch = LightSample()
    private val rotation = Quaternionf()
    private var count = 0

    fun collect(scene: Scene, space: SceneWorldSpace, scope: LocalSceneScope? = null) {
        if (scene.context.side != LogicalSide.CLIENT || scene.isClosed || !scenes.add(scene)) return
        val start = System.nanoTime()
        val r = space.rotation
        basis.rotation(orientation.set(r.x.toDouble(), r.y.toDouble(), r.z.toDouble(), r.w.toDouble()).normalize())
            .scale(space.scale.x.toDouble(), space.scale.y.toDouble(), space.scale.z.toDouble())
        rotation.set(r.x, r.y, r.z, r.w).normalize()
        scene.forEachVisibleLight(space, eye, frustum, scope, scratch) { sample ->
            val p = sample.position
            basis.transform(world.set(p.x.toDouble(), p.y.toDouble(), p.z.toDouble())).add(space.position)
            val direction = if (sample.outerCos >= 0f) rotation.transform(sample.axis, axis) else null
            point.set(
                (world.x - eye.x()).toFloat(), (world.y - eye.y()).toFloat(), (world.z - eye.z()).toFloat(),
            )
            addRelative(sample, point, direction, null)
        }
        collectParticleLights(scene, space, scope)
        collectionNanos += System.nanoTime() - start
    }

    /** Copies scratch vectors immediately. Tint is linear RGBA, direction points along the cone. */
    internal fun addRelative(
        sample: LightSample, point: Vector3fc, worldDirection: Vector3fc?, tint: Vector4fc?,
        particlePath: Any? = null, spawn: Long = 0L,
    ) {
        val intensity = sample.intensity * (tint?.w() ?: 1f)
        if (!intensity.isFinite() || intensity <= 0f) return
        val range = sample.range
        if (!range.isFinite() || range <= 0f) return
        if (!point.isFinite || !frustum.testSphere(point, range)) return
        val linear = sample.linear
        rgb.set(linear.r, linear.g, linear.b)
        if (tint != null) rgb.mul(tint.x(), tint.y(), tint.z())
        if (!rgb.isFinite || rgb.lengthSquared() == 0f) return

        val inner = sample.innerCos
        val outer = sample.outerCos
        if (outer >= 0f) {
            if (worldDirection == null) return
            axis.set(worldDirection).normalize()
            if (!axis.isFinite) return
        } else axis.zero()
        if (count < pool.size) pool[count].set(point, axis, rgb, intensity, range, inner, outer)
        else pool.add(SceneLight(point, axis, rgb, intensity, range, inner, outer))
        val settings = sample.source.shadows
        val distance = if (shadowsEnabled) settings.effectiveRange(range) else 0f
        if (distance > 0f && settings.color.a > 0f && frustum.testSphere(point, distance)) {
            val origin = if (particlePath == null) Vec3(world.x, world.y, world.z)
                else Vec3(eye.x() + point.x(), eye.y() + point.y(), eye.z() + point.z())
            val key = ShadowKey(sample.source, particlePath, spawn)
            pool[count].shadow = ShadowRequest(key, settings, origin, distance)
        }
        count++
    }

    fun finish(): List<SceneLight> = if (count == 0) emptyList() else pool.subList(0, count)

}
