package ru.hollowhorizon.hollowengine.client.render.cluster

import org.joml.Matrix4fc
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.client.render.lighting.SceneLight
import kotlin.math.abs
import kotlin.math.sqrt

/** View-space support along a unit vector. The sphere tightens coverage inside each depth slice. */
internal interface ClusterVolume {
    val center: Vector3f
    val radius: Float

    fun support(x: Float, y: Float, z: Float): Float
}

/** A volume is read immediately. A source may return the same scratch object for every index. */
internal interface ClusterVolumes {
    val size: Int
    fun volume(index: Int): ClusterVolume
}

internal class LightVolume : ClusterVolume {
    private val source = Vector3f()
    private val axis = Vector3f()
    private var range = 0f
    private var cosAngle = -1f
    private var sinAngle = 0f
    private var margin = 0f

    override val center = Vector3f()
    override var radius = 0f
        private set

    fun set(light: SceneLight, view: Matrix4fc): LightVolume {
        view.transformPosition(light.position, source)
        range = light.range
        margin = 1e-5f * (1f + maxOf(abs(source.x), abs(source.y), abs(source.z)) + range)
        center.set(source)
        radius = range + margin
        cosAngle = -1f
        if (!light.isSpot) return this

        view.transformDirection(light.direction, axis).normalize()
        if (!axis.isFinite) return this
        cosAngle = (light.outerCos - 1e-6f).coerceIn(0f, 1f)
        sinAngle = sqrt(1f - cosAngle * cosAngle)
        if (cosAngle > sinAngle) {
            val offset = range / (2f * cosAngle)
            center.fma(offset, axis)
            radius = offset + margin
        } else {
            center.fma(range * cosAngle, axis)
            radius = range * sinAngle + margin
        }
        return this
    }

    override fun support(x: Float, y: Float, z: Float): Float {
        val origin = source.dot(x, y, z) + margin
        if (cosAngle < 0f) return origin + range
        val axial = axis.dot(x, y, z)
        if (axial >= cosAngle) return origin + range
        if (axial <= -sinAngle) return origin
        return origin + range * (axial * cosAngle + sqrt(1f - axial * axial) * sinAngle)
    }
}
