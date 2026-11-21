package ru.hollowhorizon.hollowengine.client.vfx.render

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.LightTexture
import net.minecraft.util.Mth
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.client.decals.DecalGround
import ru.hollowhorizon.hollowengine.client.decals.DecalRenderer
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.InstanceBatchManager
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.MODEL_RENDER_PARAMS_KEY
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.ModelRenderParams
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.render.RenderPasses
import ru.hollowhorizon.hollowengine.client.render.RenderView
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.vfx.VFX_VIEW_KEY
import ru.hollowhorizon.hollowengine.client.vfx.VfxParticleLook

/**
 * Draws one frame worth of effects, everything but the full-screen passes, which come once the
 * level is done.
 */
object VfxFrameRenderer {
    /**
     * Draws [list] as seen from [view] into [target], which is bound. Models go through the model
     * renderer and the buffers of the game, so they take their matrices from the render system,
     * which has to hold the same view.
     */
    fun render(list: VfxDrawList, view: VfxView, target: RenderTarget) {
        renderModels(list.models)
        renderSurfaces(list, view, target)
    }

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
        if (list.meshes.isNotEmpty() || list.ribbons.isNotEmpty() || list.quads.isNotEmpty()) {
            frame.submit(RenderPasses.SURFACE) { view ->
                val vfxView = view[VFX_VIEW_KEY] ?: return@submit
                VfxMeshRenderer.render(list.meshes, vfxView)
                VfxRibbonRenderer.render(list.ribbons, vfxView)
                VfxQuadRenderer.render(list.quads, vfxView)
            }
        }
        if (list.glows && target != null) {
            frame.submit(RenderPasses.GLOW) { view ->
                val vfxView = view[VFX_VIEW_KEY] ?: return@submit
                if (VfxGlow.begin(target)) {
                    VfxMeshRenderer.renderGlow(vfxView)
                    VfxRibbonRenderer.render(list.ribbons, vfxView, glow = true)
                    VfxQuadRenderer.renderGlow(vfxView)
                    VfxGlow.finish(target)
                }
            }
        }
        if (includePost && list.posts.isNotEmpty() && target != null) {
            frame.submit(RenderPasses.POST) { view ->
                val vfxView = view[VFX_VIEW_KEY] ?: return@submit
                VfxPostProcessor.apply(list.posts, target, vfxView)
                list.posts.clear()
            }
        }
    }

    /**
     * Everything drawn with the effect shaders: the sky, then decals, meshes, ribbons and planes, then the glow
     * of whatever glows, over all of them.
     */
    fun renderSurfaces(list: VfxDrawList, view: VfxView, target: RenderTarget) {
        if (list.readsScene) VfxSceneTextures.capture(target)

        VfxSkyRenderer.render(list.skies, view)
        DecalRenderer.render(list.decals, view)
        VfxMeshRenderer.render(list.meshes, view)
        VfxRibbonRenderer.render(list.ribbons, view)
        VfxQuadRenderer.render(list.quads, view)

        if (list.glows && VfxGlow.begin(target)) {
            VfxMeshRenderer.renderGlow(view)
            VfxRibbonRenderer.render(list.ribbons, view, glow = true)
            VfxQuadRenderer.renderGlow(view)
            VfxGlow.finish(target)
        }
    }

    /**
     * Draws [list] into a panel of the editor, over what is there: a model preview. The sky and what reads the
     * scene or glows are left out, as the panel has no scene of its own to read or bloom.
     */
    fun renderInPanel(list: VfxDrawList, view: VfxView) {
        renderModels(list.models)
        DecalRenderer.render(list.decals, view)
        VfxMeshRenderer.render(list.meshes, view)
        VfxRibbonRenderer.render(list.ribbons, view)
        VfxQuadRenderer.render(list.quads, view)
    }

    private val vfxModelFrame = RenderFrame(isPreview = false)
    private val particleMatrix = Matrix4f()
    private val particleSpin = Quaternionf()

    fun renderModels(draws: List<VfxModelDraw>) {
        if (draws.isEmpty()) return
        val source = Minecraft.getInstance().renderBuffers().bufferSource()
        val view = RenderView(
            modelView = Matrix4f(RenderSystem.getModelViewMatrix()),
            projection = Matrix4f(RenderSystem.getProjectionMatrix()),
        ).with(MODEL_RENDER_PARAMS_KEY, ModelRenderParams(allowInstancing = true))

        draws.forEach { draw ->
            val mount = draw.model
            mount.ensureReady()
            mount.sceneInstance.resetPose()
            mount.sceneInstance.applyAuthoredConstraints()
            mount.markPosed()
            val context = mount.sceneRoot.scene.context as? ClientSceneContext ?: return@forEach

            val batch = draw.batch
            val particles = batch.particles
            for (slot in 0 until particles.count) {
                particleMatrix.set(batch.matrix).translate(
                    particles.positionX[slot] + batch.offset.x,
                    particles.positionY[slot] + batch.offset.y,
                    particles.positionZ[slot] + batch.offset.z,
                )
                if (draw.spec.alignToVelocity) {
                    particleMatrix.rotate(
                        VfxBillboards.facing(
                            particles.velocityX[slot],
                            particles.velocityY[slot],
                            particles.velocityZ[slot]
                        )
                    )
                }
                val look = batch.look
                val spin = batch.lookOf(slot) + VfxParticleLook.ROTATION
                val size = batch.lookOf(slot) + VfxParticleLook.SIZE
                particleMatrix.rotate(
                    particleSpin.identity().rotateZYX(
                        (look[spin + 2] + batch.spin.z) * Mth.DEG_TO_RAD,
                        (look[spin + 1] + batch.spin.y) * Mth.DEG_TO_RAD,
                        (look[spin] + batch.spin.x) * Mth.DEG_TO_RAD,
                    )
                )
                particleMatrix.scale(
                    look[size] * batch.sizeScale.x,
                    look[size + 1] * batch.sizeScale.y,
                    look[size + 2] * batch.sizeScale.z,
                )
                val light = if (draw.spec.emissive) LightTexture.FULL_BRIGHT else particles.light[slot]
                vfxModelFrame.clear()
                context.collect(vfxModelFrame, particleMatrix, light)
                vfxModelFrame.execute(view) { it == RenderPasses.OPAQUE }
                vfxModelFrame.clear()
            }
        }

        source.endBatch()
        InstanceBatchManager.flush()
        InstanceBatchManager.clear()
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
