package ru.hollowhorizon.hollowengine.client.ui.scene

import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Quaternionf
import org.joml.Quaternionfc
import org.joml.Vector4f
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.common.ui.scene.SurfaceResolution
import ru.hollowhorizon.hollowengine.common.ui.scene.valid
import kotlin.math.abs
import kotlin.math.min

internal data class HudPlacementFrame(val rect: UiRect? = null, val opacity: Float = 1f)

/** Camera-relative projection used for all HUD placements in one level pass. */
internal class HudCamera {
    private val viewProjection = Matrix4f()
    private val inverseRotation = Quaternionf()
    var origin: Vec3 = Vec3.ZERO
        private set

    fun capture(position: Vec3, orientation: Quaternionfc, projection: Matrix4fc) {
        origin = position
        // At the level hooks the global model-view stack may already be identity.
        viewProjection.set(projection).rotate(orientation.conjugate(inverseRotation))
    }

    fun clip(point: Vec3): Vector4f? {
        val relative = point.subtract(origin)
        return viewProjection.transform(Vector4f(relative.x.toFloat(), relative.y.toFloat(), relative.z.toFloat(), 1f))
            .takeIf { it.isFinite }
    }

    companion object {
        fun inView(projection: Matrix4fc, view: Matrix4fc, placement: Matrix4fc): Boolean {
            val center = placement.getColumn(3, Vector4f())
            return inside(projection.transform(view.transform(center)))
        }

        fun inside(p: Vector4f) = p.w > 0f && abs(p.x) <= p.w && abs(p.y) <= p.w && abs(p.z) <= p.w

        fun marker(
            clip: Vector4f, width: Float, height: Float, size: SurfaceResolution, clamp: Boolean, inset: Float,
        ): UiRect? {
            if (!clip.isFinite || !size.valid() || width <= 0f || height <= 0f || !inset.isFinite()) return null
            val edge = inset.coerceAtLeast(0f)
            val maxX = (width - size.width) / 2f - edge
            val maxY = (height - size.height) / 2f - edge
            if (maxX < 0f || maxY < 0f) return null
            val dx = clip.x * width / 2f
            var dy = -clip.y * height / 2f
            val visible = inside(clip)
            if (!visible && !clamp) return null
            val factor = if (visible && abs(dx) <= maxX * clip.w && abs(dy) <= maxY * clip.w) 1f / clip.w
            else {
                if (!clamp) return null
                if (dx == 0f && dy == 0f) dy = 1f
                min(if (dx == 0f) Float.POSITIVE_INFINITY else maxX / abs(dx),
                    if (dy == 0f) Float.POSITIVE_INFINITY else maxY / abs(dy))
            }
            return UiRect((width - size.width) / 2f + dx * factor, (height - size.height) / 2f + dy * factor,
                size.width.toFloat(), size.height.toFloat())
        }
    }
}
