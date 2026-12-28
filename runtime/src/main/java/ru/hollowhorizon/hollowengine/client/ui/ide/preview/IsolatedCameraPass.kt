package ru.hollowhorizon.hollowengine.client.ui.ide.preview

import com.mojang.blaze3d.platform.Lighting
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.Camera
import net.minecraft.client.DeltaTracker
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.culling.Frustum
import net.minecraft.util.Mth
import org.joml.Matrix4f
import org.lwjgl.opengl.GL11
import ru.hollowhorizon.hollowengine.bridge.mixins.client.EntityRenderDispatcherAccessor
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.InstanceBatchManager
import ru.hollowhorizon.hollowengine.client.render.RenderManager
import ru.hollowhorizon.hollowengine.client.render.ViewBuffers
import ru.hollowhorizon.hollowengine.client.render.WorldView
import ru.hollowhorizon.hollowengine.client.ui.render.withOwnRenderTarget

/** Draw the requested subjects on transparent black without entering the level or its shader pack. */
internal class IsolatedCameraPass(private val view: WorldView) : AutoCloseable {
    private val buffers = ViewBuffers()

    fun draw(level: ClientLevel, camera: Camera, delta: DeltaTracker, rotation: Matrix4f, projection: Matrix4f) {
        withOwnRenderTarget {
            RenderSystem.clearColor(0f, 0f, 0f, 0f)
            RenderSystem.clear(GL11.GL_COLOR_BUFFER_BIT or GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX)
            RenderSystem.enableDepthTest()
            RenderSystem.depthFunc(GL11.GL_LEQUAL)
            RenderSystem.getModelViewStack().set(rotation)
            RenderSystem.applyModelViewMatrix()
            if (level.effects().constantAmbientLight()) Lighting.setupNetherLevel() else Lighting.setupLevel()
            val fog = RenderSystem.getShaderFogStart()
            val far = RenderSystem.getShaderFogEnd()
            val eye = camera.position
            val stack = PoseStack()
            view.inLevel = true
            try {
                RenderSystem.setShaderFogStart(Float.MAX_VALUE)
                RenderSystem.setShaderFogEnd(Float.MAX_VALUE)
                val frustum = Frustum(rotation, projection)
                frustum.prepare(eye.x, eye.y, eye.z)
                RenderManager.prepareWorldCamera(delta.getGameTimeDeltaPartialTick(true), frustum, eye, rotation, projection)
                if (view.visibility.showsEntities) {
                    drawEntities(level, camera, delta, frustum, stack)
                }
                RenderManager.drawWorldScenes(stack, eye.x, eye.y, eye.z)
                view.reflections.prepare(view, projection)
            try {
                InstanceBatchManager.flush()
            } finally {
                view.reflections.invalidate()
            }
                view.effects.drawEffects(eye)
                view.effects.finish()
            } finally {
                view.inLevel = false
                RenderSystem.setShaderFogStart(fog)
                RenderSystem.setShaderFogEnd(far)
            }
        }
    }

    private fun drawEntities(level: ClientLevel, camera: Camera, delta: DeltaTracker, frustum: Frustum, stack: PoseStack) {
        val dispatcher = Minecraft.getInstance().entityRenderDispatcher
        val previous = dispatcher.camera
        val orientation = dispatcher.cameraOrientation()
        val picked = dispatcher.crosshairPickEntity
        val shadows = (dispatcher as EntityRenderDispatcherAccessor).`hollowengine$shouldRenderShadow`()
        val eye = camera.position
        dispatcher.prepare(level, camera, null)
        dispatcher.setRenderShadow(false)
        try {
            for (entity in level.entitiesForRendering()) {
                if (!view.visibility.shows(entity) || !dispatcher.shouldRender(entity, frustum, eye.x, eye.y, eye.z)) continue
                val partial = delta.getGameTimeDeltaPartialTick(!level.tickRateManager().isEntityFrozen(entity))
                val t = if (entity.tickCount == 0) 1.0 else partial.toDouble()
                dispatcher.render(entity,
                    Mth.lerp(t, entity.xOld, entity.x) - eye.x,
                    Mth.lerp(t, entity.yOld, entity.y) - eye.y,
                    Mth.lerp(t, entity.zOld, entity.z) - eye.z,
                    Mth.lerp(partial, entity.yRotO, entity.yRot), partial, stack, buffers.source,
                    dispatcher.getPackedLightCoords(entity, partial))
            }
            buffers.source.endBatch()
        } finally {
            dispatcher.setRenderShadow(shadows)
            dispatcher.camera = previous
            dispatcher.crosshairPickEntity = picked
            dispatcher.overrideCameraOrientation(orientation)
        }
    }

    override fun close() = buffers.close()
}
