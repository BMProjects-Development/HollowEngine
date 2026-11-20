package ru.hollowhorizon.hollowengine.client.models.internal.rendering

import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.GameRenderer
import net.minecraft.client.renderer.MultiBufferSource
import org.lwjgl.opengl.GL33
import ru.hollowhorizon.hollowengine.client.models.internal.SHADER
import ru.hollowhorizon.hollowengine.client.models.internal.drawWithShader
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.utils.shouldOverrideShaders

typealias Renderable = RenderContext.() -> Unit

interface RenderPipeline {
    /** Resolves runtime geometry before any command reads visibility or submits a batch. */
    fun addPreparation(action: () -> Unit)
    fun requireImmediateMeshes()
    fun addBatchedRenderable(action: Renderable)
    fun addInstancedRenderable(action: Renderable)
    fun addVAORenderable(action: Renderable)
    fun addSkinnable(action: () -> Unit)


    fun render(context: RenderContext) {}

    fun clear()
}


data class RenderContext(
    val stack: PoseStack,
    val source: MultiBufferSource,
    val light: Int,
    val overlay: Int,
    val allowInstancing: Boolean = false,
    val opacity: Float = 1f,
    val wireframe: Boolean = false,
    val sceneFrame: RenderFrame? = null,
)


class ListRenderPipeline : RenderPipeline {
    private val preparations = ArrayList<() -> Unit>()
    private val batchedCommands = ArrayList<Renderable>()
    private val instancedCommands = ArrayList<Renderable>()
    private val vaoCommands = ArrayList<Renderable>()
    private val skinCommands = ArrayList<() -> Unit>()
    private var immediateMeshes = false

    override fun addPreparation(action: () -> Unit) {
        preparations.add(action)
    }

    override fun requireImmediateMeshes() {
        immediateMeshes = true
    }

    override fun addBatchedRenderable(action: Renderable) {
        batchedCommands.add(action)
    }

    override fun addInstancedRenderable(action: Renderable) {
        instancedCommands.add(action)
    }

    override fun addVAORenderable(action: Renderable) {
        vaoCommands.add(action)
    }

    override fun addSkinnable(action: () -> Unit) {
        skinCommands.add(action)
    }

    override fun render(context: RenderContext) {
        for (action in preparations) action()
        for (action in batchedCommands) action(context)
        if (instancedCommands.isNotEmpty()) {
            renderInstanced(if (immediateMeshes && context.allowInstancing) context.copy(allowInstancing = false) else context)
        }
        if (vaoCommands.isNotEmpty()) renderVAO(context)
    }

    override fun clear() {
        immediateMeshes = false
        preparations.clear()
        batchedCommands.clear()
        instancedCommands.clear()
        vaoCommands.clear()
        skinCommands.clear()
    }

    fun renderVAO(context: RenderContext) {
        val activeTexture = GlStateManager._getActiveTexture()

        // Binding the saved VAO also restores its element buffer.
        val currentVAO = GL33.glGetInteger(GL33.GL_VERTEX_ARRAY_BINDING)
        val currentArrayBuffer = GL33.glGetInteger(GL33.GL_ARRAY_BUFFER_BINDING)

        transformSkinning()

        GL33.glVertexAttribI2i(3, context.overlay and FFFF, context.overlay shr 16 and FFFF) // Оверлей при ударе
        GL33.glVertexAttribI2i(4, context.light and FFFF, context.light shr 16 and FFFF) // Освещение

        RenderSystem.activeTexture(GL33.GL_TEXTURE2)
        val texture2 = GlStateManager.TEXTURES[GlStateManager.activeTexture].binding
        RenderSystem.bindTexture(HollowModelManager.lightTexture.id)
        RenderSystem.activeTexture(GL33.GL_TEXTURE1)
        val texture1 = GlStateManager.TEXTURES[GlStateManager.activeTexture].binding
        Minecraft.getInstance().gameRenderer.overlayTexture().setupOverlayColor()
        RenderSystem.bindTexture(RenderSystem.getShaderTexture(1))
        Minecraft.getInstance().gameRenderer.overlayTexture().teardownOverlayColor()
        RenderSystem.activeTexture(GL33.GL_TEXTURE0)

        val texture = GlStateManager.TEXTURES[GlStateManager.activeTexture].binding

        val shader = if (context.opacity < 1f && shouldOverrideShaders()) {
            GameRenderer.getRendertypeEntityTranslucentShader() ?: SHADER
        } else SHADER
        drawWithShader(shader) {
            for (draw in vaoCommands) context.draw()
        }

        RenderSystem.activeTexture(GL33.GL_TEXTURE2)
        RenderSystem.bindTexture(texture2)

        RenderSystem.activeTexture(GL33.GL_TEXTURE1)
        RenderSystem.bindTexture(texture1)

        RenderSystem.activeTexture(GL33.GL_TEXTURE0)
        RenderSystem.bindTexture(texture)

        RenderSystem.activeTexture(activeTexture)

        RenderSystem.glBindVertexArray(currentVAO)
        RenderSystem.glBindBuffer(GL33.GL_ARRAY_BUFFER, currentArrayBuffer)

        GlStateManager._glUseProgram(0)
    }

    /** The instanced commands set up their own draw state, whether they batch or draw right away. */
    fun renderInstanced(context: RenderContext) {
        for (draw in instancedCommands) context.draw()
    }

    private fun transformSkinning() {
        if (skinCommands.isNotEmpty()) {
            val activeTexture = GlStateManager._getActiveTexture()
            GlStateManager._glUseProgram(HollowModelManager.glProgramSkinning)
            GL33.glEnable(GL33.GL_RASTERIZER_DISCARD)
            for (skinCommand in skinCommands) skinCommand()
            GL33.glBindBuffer(GL33.GL_TEXTURE_BUFFER, 0)
            GL33.glDisable(GL33.GL_RASTERIZER_DISCARD)
            GL33.glActiveTexture(activeTexture)
        }
    }


    companion object {
        private const val FFFF = '\uffff'.code
    }
}
