package ru.hollowhorizon.hollowengine.client.textures

import com.mojang.blaze3d.platform.GlStateManager
import net.minecraft.client.Minecraft
import net.minecraft.resources.ResourceLocation
import org.lwjgl.opengl.GL33.*
import org.lwjgl.system.MemoryStack
import ru.hollowhorizon.hollowengine.HollowEngine.MODID
import java.util.EnumMap

/** One framebuffer for the requested subset of outputs. TextureManager owns the registered GL IDs. */
internal class MaterialBakeTarget(val allocation: BakeAllocation) : AutoCloseable {
    private val framebuffer = glGenFramebuffers()
    private val images = EnumMap<BakeChannel, ResourceLocation>(BakeChannel::class.java)
    val locations: Map<BakeChannel, ResourceLocation> get() = images

    fun draw(render: () -> Unit) {
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer)
        if (images.isEmpty()) allocate()
        glViewport(0, 0, allocation.width, allocation.height)
        render()
        glBindFramebuffer(GL_FRAMEBUFFER, 0)
        for (location in images.values) {
            glBindTexture(GL_TEXTURE_2D, Minecraft.getInstance().textureManager.getTexture(location).id)
            glGenerateMipmap(GL_TEXTURE_2D)
        }
    }

    private fun allocate() {
        val manager = Minecraft.getInstance().textureManager
        val attachments = IntArray(BakeChannel.entries.size)
        for (channel in allocation.channels) {
            val location = ResourceLocation.fromNamespaceAndPath(MODID, "material_bake/${++nextId}/${channel.key}")
            val id = glGenTextures()
            manager.register(location, GlTexture(id))
            images[channel] = location
            glBindTexture(GL_TEXTURE_2D, id)
            glTexImage2D(GL_TEXTURE_2D, 0, channel.format, allocation.width, allocation.height, 0, GL_RGBA, GL_UNSIGNED_BYTE, 0L)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, if (allocation.nearest) GL_NEAREST else GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_REPEAT)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_REPEAT)
            glFramebufferTexture2D(GL_FRAMEBUFFER, channel.attachment, GL_TEXTURE_2D, id, 0)
            attachments[channel.ordinal] = channel.attachment
        }
        glDrawBuffers(attachments)
        glReadBuffer(GL_NONE)
        val status = glCheckFramebufferStatus(GL_FRAMEBUFFER)
        check(status == GL_FRAMEBUFFER_COMPLETE) { "Incomplete material framebuffer ($status)" }
    }

    override fun close() {
        glDeleteFramebuffers(framebuffer)
        images.values.forEach(Minecraft.getInstance().textureManager::release)
        images.clear()
    }

    private companion object {
        var nextId = 0L
    }
}

/** Raw GL changes are confined to the bake pass. Each MRT attachment has independent blending and masks. */
internal inline fun materialBakePass(vao: Int, draw: () -> Unit) {
    val read = glGetInteger(GL_READ_FRAMEBUFFER_BINDING)
    val write = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING)
    val program = glGetInteger(GL_CURRENT_PROGRAM)
    val previousVao = glGetInteger(GL_VERTEX_ARRAY_BINDING)
    val unit = glGetInteger(GL_ACTIVE_TEXTURE)
    val texture = glGetInteger(GL_TEXTURE_BINDING_2D)
    val unpack = glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING)
    val disabled = intArrayOf(GL_SCISSOR_TEST, GL_DEPTH_TEST, GL_CULL_FACE, GL_STENCIL_TEST, GL_RASTERIZER_DISCARD,
        GL_COLOR_LOGIC_OP, GL_FRAMEBUFFER_SRGB).filter(::glIsEnabled)
    MemoryStack.stackPush().use { stack ->
        val viewport = stack.mallocInt(4)
        glGetIntegerv(GL_VIEWPORT, viewport)
        val masks = Array(BakeChannel.entries.size) { i ->
            stack.malloc(4).also { glGetBooleani_v(GL_COLOR_WRITEMASK, i, it) }
        }
        val blending = BooleanArray(masks.size) { glIsEnabledi(GL_BLEND, it) }
        try {
            glBindVertexArray(vao)
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0)
            for (cap in disabled) glDisable(cap)
            for (i in masks.indices) {
                glDisablei(GL_BLEND, i)
                glColorMaski(i, true, true, true, true)
            }
            draw()
        } finally {
            for (i in masks.indices) {
                if (blending[i]) glEnablei(GL_BLEND, i)
                val mask = masks[i]
                glColorMaski(i, mask[0].toInt() != 0, mask[1].toInt() != 0, mask[2].toInt() != 0, mask[3].toInt() != 0)
            }
            for (cap in disabled) glEnable(cap)
            glBindFramebuffer(GL_READ_FRAMEBUFFER, read)
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, write)
            glViewport(viewport[0], viewport[1], viewport[2], viewport[3])
            glBindVertexArray(previousVao)
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, unpack)
            glUseProgram(program)
            glActiveTexture(unit)
            GlStateManager._bindTexture(texture)
            glBindTexture(GL_TEXTURE_2D, texture)
        }
    }
}
