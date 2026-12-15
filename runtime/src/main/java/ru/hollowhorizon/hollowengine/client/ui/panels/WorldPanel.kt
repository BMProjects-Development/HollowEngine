package ru.hollowhorizon.hollowengine.client.ui.panels

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.LightTexture
import net.minecraft.client.renderer.RenderType
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import org.joml.Matrix4f
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.render.*
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.WorldCameraPreviewRenderer
import ru.hollowhorizon.hollowengine.client.ui.scene.HudCamera
import ru.hollowhorizon.hollowengine.client.utils.math.asMatrix4f
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.extensionOrNull
import ru.hollowhorizon.hollowengine.common.ui.panels.WorldPanelSpec
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f
import ru.hollowhorizon.hollowengine.common.utils.math.BoundsBuilder
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f

internal class WorldPanel<T : Any>(private val spec: WorldPanelSpec, private val opaque: Boolean) : AutoCloseable {
    private var content: T? = null
    private var host: Entity? = null
    private var current: UiPanelInstance? = null

    fun instance(source: T, owner: Entity?, size: SurfaceResolution, create: () -> UiPanelInstance): UiPanelInstance {
        val existing = current
        if (existing != null && content === source && host === owner && existing.size == size) return existing
        close()
        content = source
        host = owner
        return create().also {
            current = it
            UiPanels.add(it)
        }
    }

    override fun close() {
        val previous = current ?: return
        current = null
        content = null
        host = null
        UiPanels.remove(previous)
        previous.close()
    }

    fun bounds(owner: SceneObject, builder: BoundsBuilder, size: SurfaceResolution) {
        if (!owner.isVisible || !owner.isActive) return
        val w = spec.width * 0.5f
        val h = size.panelHeight(spec.width) * 0.5f
        if (h <= 0f || !h.isFinite()) return
        builder.include(Bounds3f(Vec3f(-w, -h, -0.05f), Vec3f(w, h, 0.05f)), owner.worldTransform)
    }

    fun collect(
        owner: SceneObject, frame: RenderFrame, sceneToView: Matrix4fc, light: Int,
        size: SurfaceResolution, passive: UiSurface? = null,
        instance: () -> UiPanelInstance,
    ) {
        if (!owner.isActive || !owner.isVisible || !RenderSystem.isOnRenderThread() || RenderManager.isShadowPass) return
        val width = spec.width
        val doubleSided = spec.doubleSided
        val influence = spec.influence
        val height = size.panelHeight(width)
        if (height <= 0f || !height.isFinite()) return
        val placement = Matrix4f(sceneToView).mul(owner.worldTransform.asMatrix4f()).scale(width, height, 1f)
        if (!placement.isFinite || placement.determinant() == 0f) return
        val world = !frame.isPreview && RenderManager.isWorldPass
        val main = world && !WorldCameraPreviewRenderer.isRendering
        val client = Minecraft.getInstance()
        val camera = client.gameRenderer.mainCamera
        val viewer = client.cameraEntity
        val weight = if (world && viewer != null && influence != ViewInfluence.Unrestricted) {
            val point = owner.worldPoint()
            influence.visibility(viewer, camera.position, point) {
                HudCamera.inView(RenderSystem.getProjectionMatrix(), RenderSystem.getModelViewMatrix(), placement)
            }
        } else 1f
        if (weight <= 0f) return
        val texture = if (passive != null) SceneUiImages.image(passive, SceneImageRequest(size))
        else {
            val panel = instance()
            val image = panel.render(TickHandler.renderFrame, System.nanoTime()) ?: return
            if (main && owner.scene.extensionOrNull<Entity>()?.level() === client.level) {
                panel.seenFrame = TickHandler.renderFrame
                panel.reach = spec.reach
                panel.interactive = spec.interactive
                panel.doubleSided = doubleSided
                panel.origin = camera.position
                panel.worldPlacement = Matrix4f(placement)
            }
            image
        } ?: return
        frame.viewToPreview?.let { placement.mulLocal(it) }
        val brightness = if (spec.emissive) LightTexture.FULL_BRIGHT else light
        val pass = if (opaque) RenderPasses.SURFACE else RenderPasses.TRANSLUCENT
        frame.submit(pass) { draw(placement, texture, brightness, doubleSided, weight, opaque) }
    }

    private fun draw(matrix: Matrix4f, texture: ResourceLocation, light: Int, both: Boolean, alpha: Float, opaque: Boolean) {
        val pose = PoseStack()
        pose.mulPose(matrix)
        val entry = pose.last()
        val renderType = if (opaque) RenderType.entitySolid(texture) else RenderType.entityTranslucentCull(texture)
        val buffers = Minecraft.getInstance().renderBuffers().bufferSource()
        val buffer = buffers.getBuffer(renderType)
        val mirrored = matrix.determinant3x3() < 0f
        fun face(sign: Float) {
            fun corner(x: Float, y: Float, u: Float, v: Float) {
                buffer.addVertex(entry, sign * x, y, 0f).setColor(255, 255, 255, (255f * alpha).toInt())
                    .setUv(u, v).setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(entry, 0f, 0f, sign)
            }
            val start = if (mirrored) 0.5f else -0.5f
            corner(start, -0.5f, start + 0.5f, 1f)
            corner(-start, -0.5f, 0.5f - start, 1f)
            corner(-start, 0.5f, 0.5f - start, 0f)
            corner(start, 0.5f, start + 0.5f, 0f)
        }
        face(1f)
        if (both) face(-1f)
        buffers.endBatch(renderType)
    }
}
