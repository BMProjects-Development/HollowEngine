package ru.hollowhorizon.hollowengine.client.render.lighting

import org.joml.Vector3f
import org.joml.Vector3fc
import org.joml.Vector4f
import org.joml.Vector4fc
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.ShadowRequest
import ru.hollowhorizon.hollowengine.common.scene.LightSource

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
    internal var volumeSource: LightSource? = null
    internal var record = -1
    internal var frameAspect = 1f
    internal var projector: ProjectorLens? = null
        private set
    private var right: Vector3f? = null
    private var window: Vector4f? = null
    internal val projectorRight: Vector3fc get() = checkNotNull(right)

    internal fun medium(source: LightSource, worldRight: Vector3fc?) {
        volumeSource = source
        if (worldRight != null && projector == null) {
            val axis = right ?: Vector3f().also { right = it }
            axis.set(worldRight)
        }
    }
    internal var projectorWindow: Vector4fc? = null
        private set

    internal fun project(lens: ProjectorLens, worldRight: Vector3fc, uv: Vector4fc?) {
        projector = lens
        val target = right ?: Vector3f().also { right = it }
        target.set(worldRight)
        if (uv != null) {
            val frame = window ?: Vector4f().also { window = it }
            projectorWindow = frame.set(uv)
        }
    }

    internal fun clearFrame() {
        record = -1
        frameAspect = 1f
        volumeSource = null
        shadow = null
        projector = null
        projectorWindow = null
    }

    internal fun set(
        position: Vector3fc, direction: Vector3fc, color: Vector3fc,
        intensity: Float, range: Float, innerCos: Float, outerCos: Float,
    ) {
        point.set(position)
        clearFrame()
        axis.set(direction)
        rgb.set(color)
        this.intensity = intensity
        this.range = range
        this.innerCos = innerCos
        this.outerCos = outerCos
    }
}
