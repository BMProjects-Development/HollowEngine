package ru.hollowhorizon.hollowengine.client.render.lighting

import org.joml.Vector3f
import org.joml.Vector3fc
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.ShadowRequest

/** Camera-relative blocks and linear RGB. A spot points away from its source. Valid for this view's frame. */
class SceneLight internal constructor(
    position: Vector3fc, direction: Vector3fc, color: Vector3fc,
    intensity: Float, range: Float, innerCos: Float, outerCos: Float,
) {
    private val point = Vector3f(position)
    private val axis = Vector3f(direction)
    private val rgb = Vector3f(color)

    val position: Vector3fc get() = point
    val direction: Vector3fc get() = axis
    val color: Vector3fc get() = rgb
    var intensity = intensity
        private set
    var range = range
        private set
    var innerCos = innerCos
        private set
    var outerCos = outerCos
        private set
    val isSpot: Boolean get() = outerCos >= 0f
    internal var shadow: ShadowRequest? = null

    internal fun set(
        position: Vector3fc, direction: Vector3fc, color: Vector3fc,
        intensity: Float, range: Float, innerCos: Float, outerCos: Float,
    ) {
        point.set(position)
        shadow = null
        axis.set(direction)
        rgb.set(color)
        this.intensity = intensity
        this.range = range
        this.innerCos = innerCos
        this.outerCos = outerCos
    }
}
