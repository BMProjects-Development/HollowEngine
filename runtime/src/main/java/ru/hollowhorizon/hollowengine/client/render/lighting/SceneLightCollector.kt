package ru.hollowhorizon.hollowengine.client.render.lighting

import org.joml.*
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.client.decals.DecalCollector
import ru.hollowhorizon.hollowengine.client.decals.hasDecalSources
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.ShadowKey
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.ShadowRequest
import ru.hollowhorizon.hollowengine.common.config.LocalShadowQuality
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.*
import kotlin.math.abs

/** Collect after posing, before geometry culling. An off-screen bone can still light visible surfaces. */
internal class SceneLightCollector(
    internal val eye: Vector3dc,
    internal val view: Matrix4fc,
    internal val projection: Matrix4fc,
    private val pool: MutableList<SceneLight> = ArrayList(),
    internal val shadowQuality: LocalShadowQuality = LocalShadowQuality.DEFAULT,
    private val preview: Boolean = false,
) {
    private var decals: DecalCollector? = null
    internal fun finishDecals() = decals?.finish().orEmpty()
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
    private val up = Vector3f()
    private val right = Vector3f()
    private val rgb = Vector3f()
    private val scratch = LightSample()
    private val rotation = Quaternionf()
    private var count = 0

    fun collect(scene: Scene, space: SceneWorldSpace, scope: LocalSceneScope? = null) {
        if (scene.context.side != LogicalSide.CLIENT || scene.isClosed || !scenes.add(scene)) return
        val start = System.nanoTime()
        if (!preview && scene.hasDecalSources) {
            val receiver = decals ?: DecalCollector(eye, view, projection).also { decals = it }
            receiver.collect(scene, space, scope)
        }
        val r = space.rotation
        basis.rotation(orientation.set(r.x.toDouble(), r.y.toDouble(), r.z.toDouble(), r.w.toDouble()).normalize())
            .scale(space.scale.x.toDouble(), space.scale.y.toDouble(), space.scale.z.toDouble())
        rotation.set(r.x, r.y, r.z, r.w).normalize()
        scene.forEachVisibleLight(space, eye, frustum, scope, scratch) { sample ->
            val p = sample.position
            basis.transform(world.set(p.x.toDouble(), p.y.toDouble(), p.z.toDouble())).add(space.position)
            point.set(
                (world.x - eye.x()).toFloat(), (world.y - eye.y()).toFloat(), (world.z - eye.z()).toFloat(),
            )
            val direction = if (sample.source is SpotLight) rotation.transform(sample.rotation.transform(axis.set(0f, 0f, -1f))) else null
            if (direction != null && (sample.source.volume.enabled || sample.projection != null)) {
                rotation.transform(sample.rotation.transform(up.set(0f, 1f, 0f)))
            }
            val lens = sample.projection?.let {
                if (sample.intensity <= 0f) return@forEachVisibleLight
                ProjectorLens.resolve(checkNotNull(sample.source.sceneObject), it) ?: return@forEachVisibleLight
            }
            addRelative(sample, point, direction, null, lens, up)
        }
        collectParticleLights(scene, space, scope)
        collectionNanos += System.nanoTime() - start
    }

    /** Copies scratch vectors immediately. Tint is linear RGBA, direction points along the cone. */
    internal fun addRelative(
        sample: LightSample, point: Vector3fc, worldDirection: Vector3fc?, tint: Vector4fc?,
        projector: ProjectorLens?, worldUp: Vector3fc,
        particlePath: Any? = null, spawn: Long = 0L, window: Vector4fc? = null,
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

        val inner = projector?.outerCos ?: sample.innerCos
        val outer = projector?.outerCos ?: sample.outerCos
        if (outer >= 0f) {
            if (worldDirection == null) return
            axis.set(worldDirection).normalize()
            if (!axis.isFinite) return
            if (projector != null || sample.source.volume.enabled) {
                axis.cross(worldUp, right).normalize()
                if (!right.isFinite) {
                    if (projector != null) return
                    if (abs(axis.y) < 0.99f) right.set(-axis.z, 0f, axis.x)
                    else right.set(0f, axis.z, -axis.y)
                    right.normalize()
                }
            }
        } else axis.zero()
        if (count < pool.size) pool[count].set(point, axis, rgb, intensity, range, inner, outer)
        else pool.add(SceneLight(point, axis, rgb, intensity, range, inner, outer))
        if (projector != null) pool[count].project(projector, right, window)
        if (sample.source.volume.enabled) pool[count].medium(sample.source, if (outer >= 0f) right else null)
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
