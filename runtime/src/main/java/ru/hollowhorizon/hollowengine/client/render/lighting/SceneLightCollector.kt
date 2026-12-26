package ru.hollowhorizon.hollowengine.client.render.lighting

import org.joml.*
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.*
import kotlin.math.cos

private val LIGHT_TYPES = listOf(PointLight::class, SpotLight::class)

internal val Scene.hasLightSources: Boolean
    get() = LIGHT_TYPES.any { activeBindings(it).isNotEmpty() }

/** Collect after posing, before geometry culling. An off-screen bone can still light visible surfaces. */
internal class SceneLightCollector(
    private val eye: Vector3dc,
    view: Matrix4fc,
    projection: Matrix4fc,
) {
    private val frustum = FrustumIntersection(Matrix4f(projection).mul(view))
    private val lights = ArrayList<SceneLight>()
    private val scenes = HashSet<Scene>()
    private val world = Vector3d()

    fun collect(scene: Scene, space: SceneWorldSpace, scope: LocalSceneScope? = null) {
        if (scene.context.side != LogicalSide.CLIENT || scene.isClosed || !scenes.add(scene)) return
        for (type in LIGHT_TYPES) {
            for ((owner, id) in scene.activeBindings(type)) {
                if (owner !is SceneObject || !owner.isVisible || owner.spatialScope !== scope) continue
                val source = owner.component(id) as? LightSource ?: continue
                sample(owner, source, space)?.let(lights::add)
            }
        }
    }

    fun sorted(): List<SceneLight> = lights.sortedWith(ORDER)

    private fun sample(node: SceneObject, source: LightSource, space: SceneWorldSpace): SceneLight? {
        val range = source.effectiveRange
        if (range <= 0f) return null
        val tint = source.color
        val intensity = source.intensity * tint.a.coerceIn(0f, 1f)
        if (!intensity.isFinite() || intensity <= 0f) return null
        space.toWorld(node.worldTransform.getTranslation(), world).sub(eye)
        val position = Vector3f(world.x.toFloat(), world.y.toFloat(), world.z.toFloat())
        if (!position.isFinite || !frustum.testSphere(position, range)) return null

        val linear = tint.toLinear()
        val color = Vector3f(linear.r, linear.g, linear.b)
        if (!color.isFinite || color.lengthSquared() == 0f) return null
        return when (source) {
            is PointLight -> SceneLight(position, Vector3f(), color, intensity, range, -1f, -1f)
            is SpotLight -> {
                val inner = source.innerAngle
                val outer = source.outerAngle
                if (!inner.isFinite() || !outer.isFinite() || outer <= 0f) return null
                val limit = outer.coerceAtMost(90f)
                val rotation = space.rotation * node.parentRotation * node.localTransform.rotation
                val direction = Quaternionf(rotation.x, rotation.y, rotation.z, rotation.w)
                    .normalize().transform(Vector3f(0f, 0f, -1f))
                if (!direction.isFinite) return null
                SceneLight(position, direction, color, intensity, range,
                    coneCos(inner.coerceIn(0f, limit)), coneCos(limit))
            }
        }
    }

    private fun coneCos(degrees: Float): Float = cos(Math.toRadians(degrees.toDouble())).toFloat()

    private companion object {
        val XYZ = compareBy<Vector3fc>({ it.x() }, { it.y() }, { it.z() })
        val ORDER = compareByDescending<SceneLight> { it.importance }
            .thenBy(XYZ) { it.position }
            .thenBy(XYZ) { it.direction }
            .thenBy(XYZ) { it.color }
            .thenBy { it.intensity }
            .thenBy { it.range }
            .thenBy { it.innerCos }
            .thenBy { it.outerCos }
    }
}
