package ru.hollowhorizon.hollowengine.client.models.internal.rendering

import org.joml.Matrix4f
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.client.models.internal.v2.MeshSurface
import ru.hollowhorizon.hollowengine.client.utils.math.copyTo
import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f

/** Test the primitive's local box using exactly the transforms that the vertex shader will receive. */
internal class ModelFrustum {
    private val clip = Matrix4f()
    private val node = Matrix4f()
    private val combined = Matrix4f()

    fun set(projection: Matrix4fc, modelView: Matrix4fc) {
        clip.set(projection).mul(modelView)
    }

    fun visible(surface: MeshSurface, sceneToView: Matrix4fc): Boolean {
        if (surface.primitive.isDynamic) return true
        val bounds = surface.primitive.localBounds ?: return true
        return visible(bounds, surface.matrix, sceneToView)
    }

    fun visible(bounds: Bounds3f, transform: Mat4f, sceneToView: Matrix4fc): Boolean {
        combined.set(clip).mul(sceneToView).mul(transform.copyTo(node))
        val lo = bounds.min
        val hi = bounds.max
        return combined.testAab(lo.x, lo.y, lo.z, hi.x, hi.y, hi.z)
    }
}
