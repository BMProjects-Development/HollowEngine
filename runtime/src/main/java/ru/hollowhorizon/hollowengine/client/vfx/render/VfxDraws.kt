package ru.hollowhorizon.hollowengine.client.vfx.render

import com.mojang.blaze3d.pipeline.RenderTarget
import org.joml.Matrix4f
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.client.decals.DecalGround
import ru.hollowhorizon.hollowengine.client.decals.DecalRenderer
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.render.RenderPasses
import ru.hollowhorizon.hollowengine.client.vfx.VFX_VIEW_KEY

/**
 * Draws one frame worth of effects, everything but the full-screen passes, which come once the
 * level is done.
 */
object VfxFrameRenderer {
    /**
     * Submits the surface and post passes for [list] into [frame] so custom passes registered via
     * [RenderPasses] execute in exact pass order alongside engine draws.
     */
    fun submitPasses(frame: RenderFrame, list: VfxDrawList, target: RenderTarget? = null, includePost: Boolean = true) {
        if (list.skies.isNotEmpty()) {
            frame.submit(RenderPasses.SKY) { view ->
                view[VFX_VIEW_KEY]?.let { VfxSkyRenderer.render(list.skies, it) }
            }
        }
        if (list.decals.isNotEmpty()) {
            frame.submit(RenderPasses.DECAL) { view ->
                view[VFX_VIEW_KEY]?.let { DecalRenderer.render(list.decals, it) }
            }
        }
        if (list.hasSurfaces) {
            frame.submit(RenderPasses.SURFACE) { view ->
                val vfxView = view[VFX_VIEW_KEY] ?: return@submit
                drawGeometry(list, vfxView)
            }
        }
        if (target != null && (list.glows || VfxGlow.pending(target))) {
            frame.submit(RenderPasses.GLOW) { view ->
                val vfxView = view[VFX_VIEW_KEY] ?: return@submit
                drawGlow(list, vfxView, target)
            }
        }
        if (includePost && target != null) submitPosts(frame, list, target)
    }

    internal fun submitPosts(frame: RenderFrame, list: VfxDrawList, target: RenderTarget) {
        if (list.posts.isEmpty()) return
        frame.submit(RenderPasses.POST) { view ->
            val vfxView = view[VFX_VIEW_KEY] ?: return@submit
            VfxPostProcessor.apply(list.posts, target, vfxView)
            list.posts.clear()
        }
    }

    /**
     * Draw the sky, decals, ribbons and the shared glow buffer.
     */
    fun renderSurfaces(list: VfxDrawList, view: VfxView, target: RenderTarget) {
        VfxSceneTextures.prepare(target, list.requiredSceneMask())

        VfxSkyRenderer.render(list.skies, view)
        DecalRenderer.render(list.decals, view)
        drawGeometry(list, view)
        if (list.glows || VfxGlow.pending(target)) drawGlow(list, view, target)
    }

    internal fun drawGeometry(list: VfxDrawList, view: VfxView) {
        VfxRibbonRenderer.render(list.ribbons, view)
    }

    private fun drawGlow(list: VfxDrawList, view: VfxView, target: RenderTarget) {
        if (VfxGlow.begin(target)) {
            VfxRibbonRenderer.render(list.ribbons, view, glow = true)
            VfxGlow.finish(target)
        }
    }

}

/**
 * The view of the game camera, whose space is camera-relative world space.
 */
fun VfxView.Companion.ofCamera(
    modelView: Matrix4f,
    projection: Matrix4f,
    time: Float,
    decalGround: DecalGround? = null,
): VfxView {
    val screenToWorld = Matrix4f(projection).mul(modelView).invert()
    val center = screenToWorld.transformProject(Vector3f(0f, 0f, 0.5f))
    return VfxView(
        modelView = Matrix4f(modelView),
        projection = Matrix4f(projection),
        right = screenToWorld.transformProject(Vector3f(1f, 0f, 0.5f)).sub(center).normalize(),
        up = screenToWorld.transformProject(Vector3f(0f, 1f, 0.5f)).sub(center).normalize(),
        eye = Vector3f(),
        time = time,
        decalGround = decalGround,
    )
}
