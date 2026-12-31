package ru.hollowhorizon.hollowengine.client.render.lighting

import org.joml.Matrix4f
import org.joml.Vector3f
import org.joml.Vector4f
import ru.hollowhorizon.hollowengine.client.render.relativeTo
import ru.hollowhorizon.hollowengine.client.utils.math.copyTo
import ru.hollowhorizon.hollowengine.client.vfx.SceneVfxEffects
import ru.hollowhorizon.hollowengine.client.vfx.isFullUvWindow
import ru.hollowhorizon.hollowengine.client.vfx.vfxEffects
import ru.hollowhorizon.hollowengine.common.scene.LocalSceneScope
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldSpace
import ru.hollowhorizon.hollowengine.common.scene.SpotLight
import ru.hollowhorizon.hollowengine.common.scene.spatialScope
import ru.hollowhorizon.hollowengine.common.utils.MutableColor

/** Live particles bypass the persistent index. Their emitter owns both simulation and template lifetime. */
internal fun SceneLightCollector.collectParticleLights(scene: Scene, space: SceneWorldSpace, scope: LocalSceneScope?) {
    val effects = if (scope == null) scene.vfxEffects else scope.extensionOrNull(SceneVfxEffects::class)
    if (effects == null || !effects.hasDraws) return
    val emitters = effects.emitters
    if (emitters.none { it.lightBranches.isNotEmpty() && it.particles.count > 0 }) return

    val placement = space.relativeTo(Matrix4f(), eye.x(), eye.y(), eye.z())
    val base = Matrix4f()
    val relative = Vector3f()
    val sample = LightSample()
    val direction = Vector3f()
    val up = Vector3f()
    val linear = MutableColor()
    val tint = Vector4f()
    for (emitter in emitters) {
        if (emitter.lightBranches.isEmpty() || emitter.particles.count == 0 || !emitter.isNodeActive ||
            emitter.owner.spatialScope !== scope) continue
        emitter.simToRender.copyTo(base).mulLocal(placement)
        for ((path, light, id) in emitter.lightBranches) {
            if (!path.visible(id)) continue
            sample.read(light)
            if (sample.intensity <= 0f || sample.range <= 0f) continue
            val projection = sample.projection
            var lens: ProjectorLens? = null
            val shadowed = shadowsEnabled && light.shadows.enabled
            path.forEach(base, view) { index, matrix, color, uv ->
                if (color.w() <= 0f) return@forEach
                base.transformPosition(relative.set(matrix.m30(), matrix.m31(), matrix.m32()))
                val axis = if (light is SpotLight) {
                    base.transformDirection(direction.set(-matrix.m20(), -matrix.m21(), -matrix.m22()))
                } else null
                val window = if (projection == null || uv.isFullUvWindow) null else uv
                if (light.volume.enabled && axis != null) base.transformDirection(up.set(matrix.m10(), matrix.m11(), matrix.m12()))
                if (projection != null) {
                    if (window != null && (!window.isFinite || window.z() == 0f || window.w() == 0f)) return@forEach
                    if (lens == null) lens = ProjectorLens.resolve(path.owner, projection, window)
                    if (lens == null) return@forEach
                    base.transformDirection(up.set(matrix.m10(), matrix.m11(), matrix.m12()))
                }
                val filter = if (color.x() == 1f && color.y() == 1f && color.z() == 1f && color.w() == 1f) null else {
                    linear.set(color.x(), color.y(), color.z(), color.w()).toLinear(linear)
                    tint.set(linear.r, linear.g, linear.b, linear.a.coerceIn(0f, 1f))
                }
                val spawn = if (shadowed) emitter.particles.spawnId(index) else 0L
                addRelative(sample, relative, axis, filter, lens, up, path, spawn, window)
            }
        }
    }
}
