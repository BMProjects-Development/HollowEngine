package ru.hollowhorizon.hollowengine.client.render.lighting

import org.joml.Quaternionf
import ru.hollowhorizon.hollowengine.common.scene.LightSource
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.SpotLight
import ru.hollowhorizon.hollowengine.common.scene.parentRotation
import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.common.utils.MutableColor
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import kotlin.math.cos

/** Pose in scene coordinates, radiometry independent of host and camera. */
internal class LightSample {
    lateinit var source: LightSource
        private set
    val position = MutableVec3f()
    val rotation = Quaternionf()
    val linear = MutableColor()
    var intensity = 0f
        private set
    var range = 0f
        private set
    var innerCos = -1f
        private set
    var outerCos = -1f
        private set
    val projection get() = (source as? SpotLight)?.projection

    fun read(source: LightSource) {
        this.source = source
        source.color.toLinear(linear)
        intensity = source.intensity * linear.a.coerceIn(0f, 1f)
        range = source.effectiveRange
        innerCos = -1f
        outerCos = -1f
        if (source is SpotLight) {
            val image = source.projection
            if (image != null) {
                val texture = image.texture
                if (texture is TextureSource.Asset && texture.location.isBlank()) intensity = 0f
                return
            }
            val inner = source.innerAngle
            val outer = source.outerAngle
            if (!inner.isFinite() || !outer.isFinite() || outer <= 0f) {
                intensity = 0f
                return
            }
            val limit = outer.coerceAtMost(90f)
            innerCos = coneCos(inner.coerceIn(0f, limit))
            outerCos = coneCos(limit)
        }
    }

    fun pose(node: SceneObject) {
        val matrix = node.worldTransform
        position.set(matrix.m03, matrix.m13, matrix.m23)
        if (source is SpotLight) {
            val turn = node.parentRotation * node.localTransform.rotation
            rotation.set(turn.x, turn.y, turn.z, turn.w).normalize()
        }
    }

    private fun coneCos(degrees: Float): Float = cos(Math.toRadians(degrees.toDouble())).toFloat()
}
