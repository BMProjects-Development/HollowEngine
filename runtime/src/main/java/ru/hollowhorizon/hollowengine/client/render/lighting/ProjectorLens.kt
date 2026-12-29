package ru.hollowhorizon.hollowengine.client.render.lighting

import org.joml.Vector4fc
import ru.hollowhorizon.hollowengine.client.textures.SceneTextures
import ru.hollowhorizon.hollowengine.common.models.MaterialInstance
import ru.hollowhorizon.hollowengine.common.scene.LightProjection
import ru.hollowhorizon.hollowengine.common.scene.SceneCamera
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.tan

/** Metadata shared by all particles in a branch. No texture is bound while collecting lights. */
internal class ProjectorLens private constructor(
    val owner: SceneObject, val texture: TextureSource, val slopeY: Float, val aspect: Float,
    private val outputScale: Float?,
) {
    val outerCos = if (outputScale != null) 0f else 1f / hypot(1f, hypot(slopeY, slopeY * aspect))

    fun frameAspect(width: Int, height: Int): Float = if (outputScale != null) width.toFloat() / height * outputScale else aspect

    companion object {
        fun resolve(node: SceneObject, projection: LightProjection, window: Vector4fc? = null): ProjectorLens? {
            val fov = projection.fieldOfView
            if (!fov.isFinite() || fov <= 0f || fov >= 180f) return null
            val slope = tan(Math.toRadians(fov.toDouble()) * 0.5).toFloat()
            val source = projection.texture
            val crop = if (window == null) 1f else abs(window.z() / window.w())
            val manual = projection.aspectRatio
            val provider = if (manual == null && source is TextureSource.Output) source.resolve(node) else null
            val size = if (manual == null) SceneTextures.size(node, source)?.takeIf { (w, h) -> w > 0 && h > 0 } else null
            val aspect = manual ?: if (size == null) crop else size.first.toFloat() / size.second * crop
            val width = slope * aspect
            if (!width.isFinite() || width <= 0f || !(0.5f / width).isFinite() || !(0.5f / slope).isFinite()) return null
            val matchOutput = manual == null && when (provider) {
                is MaterialInstance -> false
                is SceneCamera -> provider.matchViewport && !provider.fixedResolution
                else -> size == null
            }
            return ProjectorLens(node, source, slope, aspect, if (matchOutput) crop else null)
        }
    }
}
