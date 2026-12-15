package ru.hollowhorizon.hollowengine.client.ui.scene

import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Vector4f
import ru.hollowhorizon.hollowengine.client.render.RenderManager
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.WorldCameraPreviewRenderer
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderLevelStageEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderStage
import ru.hollowhorizon.hollowengine.common.ui.scene.SurfaceResolution
import ru.hollowhorizon.hollowengine.common.ui.scene.valid
import kotlin.math.abs
import kotlin.math.min

internal data class HudPlacementFrame(val rect: UiRect? = null, val opacity: Float = 1f)

/** Clip space is retained until the HUD supplies its actual GUI-scaled viewport. */
@ClientOnly
internal object HudCamera {
    private val camera = Matrix4f()
    private var origin: Vec3? = null

    fun reset() { origin = null }

    @SubscribeEvent
    fun capture(event: RenderLevelStageEvent) {
        if (event.stage != RenderStage.AFTER_SKY || RenderManager.isShadowPass || WorldCameraPreviewRenderer.isRendering) return
        origin = event.camera.position
        camera.set(event.projectionMatrix).mul(RenderSystem.getModelViewMatrix())
    }

    fun clip(point: Vec3): Vector4f? {
        val relative = point.subtract(origin ?: return null)
        return camera.transform(Vector4f(relative.x.toFloat(), relative.y.toFloat(), relative.z.toFloat(), 1f))
            .takeIf { it.isFinite }
    }

    fun contains(point: Vec3): Boolean = clip(point)?.let(::inside) == true

    fun inView(projection: Matrix4fc, view: Matrix4fc, placement: Matrix4fc): Boolean {
        val center = placement.getColumn(3, Vector4f())
        return inside(projection.transform(view.transform(center)))
    }

    private fun inside(p: Vector4f) = p.w > 0f && abs(p.x) <= p.w && abs(p.y) <= p.w && abs(p.z) <= p.w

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
