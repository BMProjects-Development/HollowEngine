package ru.hollowhorizon.hollowengine.client.render

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.platform.GlStateManager
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL33.*
import org.lwjgl.opengl.GL45.glGetNamedRenderbufferParameteri
import org.lwjgl.opengl.GL45.glGetTextureLevelParameteri

/** A render-thread snapshot owned by one view and pass. Only a successful capture publishes textures. */
internal class SceneTextureCopy(private val colorFilter: Int = GL_NEAREST) : AutoCloseable {
    private var framebuffer = 0
    private var colorFramebuffer = 0
    private val colorStorage = FrameStorage.Entry { releaseColor() }
    private val depthStorage = FrameStorage.Entry { releaseDepth() }
    private var color = 0
    private var depth = 0
    private var colorFormat = GL_NONE
    private var depthFormat = GL_NONE
    private var captured = 0
    private var allocatedWidth = 0
    private var allocatedHeight = 0

    /** The requested viewport, also for shaders that only use its dimensions. */
    var width = 0
        private set
    var height = 0
        private set
    val colorTexture: Int get() = if (captured and GL_COLOR_BUFFER_BIT != 0) color else 0
    val depthTexture: Int get() = if (captured and GL_DEPTH_BUFFER_BIT != 0) depth else 0

    /** End the pass without discarding storage shared across frames. */
    fun invalidate() {
        captured = 0
        width = 0
        height = 0
    }

    fun capture(source: RenderTarget, mask: Int = BOTH): Boolean {
        if (mask == 0) {
            invalidate()
            width = source.width
            height = source.height
            return true
        }
        return capture(
            source.frameBufferId, GL_COLOR_ATTACHMENT0, 0, 0, source.width, source.height, mask,
            glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING),
        )
    }

    /** Normalized texture coordinates cover only this viewport, including when its origin is nonzero. */
    fun captureBound(viewport: IntArray, mask: Int = BOTH): Boolean {
        val draw = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING)
        val buffer = if (mask and GL_COLOR_BUFFER_BIT != 0) glGetInteger(GL_DRAW_BUFFER0) else GL_NONE
        return capture(draw, buffer, viewport[0], viewport[1], viewport[2], viewport[3], mask, draw)
    }

    private fun capture(
        source: Int, buffer: Int, x: Int, y: Int, w: Int, h: Int, mask: Int, draw: Int,
    ): Boolean {
        invalidate()
        require(mask != 0 && mask and BOTH == mask)
        if (source <= 0 || source == framebuffer || x < 0 || y < 0 || w <= 0 || h <= 0) return false
        val read = glGetInteger(GL_READ_FRAMEBUFFER_BINDING)
        val scissor = glIsEnabled(GL_SCISSOR_TEST)
        val copyColor = mask and GL_COLOR_BUFFER_BIT != 0
        val copyDepth = mask and GL_DEPTH_BUFFER_BIT != 0
        GlStateManager._glBindFramebuffer(GL_READ_FRAMEBUFFER, source)
        val originalBuffer = if (copyColor) glGetInteger(GL_READ_BUFFER) else GL_NONE
        try {
            val rgb = if (copyColor) readColorFormat(buffer) else GL_NONE
            val z = if (copyDepth) readDepthFormat() else GL_NONE
            if ((copyColor && rgb == GL_NONE) || (copyDepth && z == GL_NONE)) return false
            if (copyColor && originalBuffer != buffer) glReadBuffer(buffer)
            if (glCheckFramebufferStatus(GL_READ_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) return false
            if (!prepare(w, h, rgb, z)) return false
            if (scissor) glDisable(GL_SCISSOR_TEST)
            glBlitFramebuffer(x, y, x + w, y + h, 0, 0, w, h, mask, GL_NEAREST)
            width = w
            height = h
            captured = mask
            return true
        } finally {
            if (scissor) glEnable(GL_SCISSOR_TEST)
            if (copyColor && originalBuffer != buffer) glReadBuffer(originalBuffer)
            GlStateManager._glBindFramebuffer(GL_READ_FRAMEBUFFER, read)
            GlStateManager._glBindFramebuffer(GL_DRAW_FRAMEBUFFER, draw)
        }
    }

    private fun attachment(point: Int, property: Int) =
        glGetFramebufferAttachmentParameteri(GL_READ_FRAMEBUFFER, point, property)

    private fun readColorFormat(buffer: Int): Int {
        if (buffer == GL_NONE || attachment(buffer, GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE) == GL_NONE) return GL_NONE
        return when (attachment(buffer, GL_FRAMEBUFFER_ATTACHMENT_COMPONENT_TYPE)) {
            GL_UNSIGNED_NORMALIZED -> GL_RGBA8
            GL_FLOAT -> GL_RGBA16F
            else -> GL_NONE
        }
    }

    private fun readDepthFormat(): Int {
        val kind = attachment(GL_DEPTH_ATTACHMENT, GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE)
        if (kind == GL_NONE) return GL_NONE
        val caps = GL.getCapabilities()
        if (caps.OpenGL45 || caps.GL_ARB_direct_state_access) {
            val name = attachment(GL_DEPTH_ATTACHMENT, GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME)
            val format = when (kind) {
                GL_RENDERBUFFER -> glGetNamedRenderbufferParameteri(name, GL_RENDERBUFFER_INTERNAL_FORMAT)
                GL_TEXTURE -> {
                    val level = attachment(GL_DEPTH_ATTACHMENT, GL_FRAMEBUFFER_ATTACHMENT_TEXTURE_LEVEL)
                    glGetTextureLevelParameteri(name, level, GL_TEXTURE_INTERNAL_FORMAT)
                }
                else -> return GL_NONE
            }
            if (format != GL_DEPTH_COMPONENT && format != GL_DEPTH_STENCIL) return format
        }

        val bits = attachment(GL_DEPTH_ATTACHMENT, GL_FRAMEBUFFER_ATTACHMENT_DEPTH_SIZE)
        var stencil = attachment(GL_DEPTH_ATTACHMENT, GL_FRAMEBUFFER_ATTACHMENT_STENCIL_SIZE)
        if (stencil == 0 && attachment(GL_STENCIL_ATTACHMENT, GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE) == kind &&
            attachment(GL_STENCIL_ATTACHMENT, GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME) ==
            attachment(GL_DEPTH_ATTACHMENT, GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME)
        ) {
            stencil = attachment(GL_STENCIL_ATTACHMENT, GL_FRAMEBUFFER_ATTACHMENT_STENCIL_SIZE)
        }
        val type = attachment(GL_DEPTH_ATTACHMENT, GL_FRAMEBUFFER_ATTACHMENT_COMPONENT_TYPE)
        return sceneDepthFormat(bits, stencil, type)
    }

    /** Shares the snapshot's color allocation. The depth copy must stay sampleable during post draws. */
    fun postColor(source: RenderTarget): Int {
        val draw = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING)
        val read = glGetInteger(GL_READ_FRAMEBUFFER_BINDING)
        try {
            GlStateManager._glBindFramebuffer(GL_READ_FRAMEBUFFER, source.frameBufferId)
            val rgb = readColorFormat(GL_COLOR_ATTACHMENT0)
            if (rgb == GL_NONE || !prepare(source.width, source.height, rgb, GL_NONE)) return 0
            if (colorFramebuffer == 0) {
                colorFramebuffer = glGenFramebuffers()
                GlStateManager._glBindFramebuffer(GL_DRAW_FRAMEBUFFER, colorFramebuffer)
                glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, color, 0)
                if (glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
                    glDeleteFramebuffers(colorFramebuffer)
                    colorFramebuffer = 0
                    return 0
                }
            }
            return color
        } finally {
            GlStateManager._glBindFramebuffer(GL_READ_FRAMEBUFFER, read)
            GlStateManager._glBindFramebuffer(GL_DRAW_FRAMEBUFFER, draw)
        }
    }

    fun bindPostColor() {
        check(colorFramebuffer != 0)
        GlStateManager._glBindFramebuffer(GL_DRAW_FRAMEBUFFER, colorFramebuffer)
    }

    /** Resize in place. Requesting color and depth on alternating frames keeps both allocations. */
    private fun prepare(w: Int, h: Int, rgb: Int, z: Int): Boolean {
        val create = framebuffer == 0
        if (create) {
            framebuffer = glGenFramebuffers()
            val source = glGetInteger(GL_READ_FRAMEBUFFER_BINDING)
            GlStateManager._glBindFramebuffer(GL_READ_FRAMEBUFFER, framebuffer)
            glReadBuffer(GL_NONE)
            if (color != 0) glFramebufferTexture2D(GL_READ_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, color, 0)
            if (depth != 0) glFramebufferTexture2D(GL_READ_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_TEXTURE_2D, depth, 0)
            GlStateManager._glBindFramebuffer(GL_READ_FRAMEBUFFER, source)
        }
        GlStateManager._glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer)

        if (rgb != GL_NONE) colorStorage.touch()
        if (z != GL_NONE) depthStorage.touch()
        val nextColor = if (rgb == GL_NONE || colorFormat == GL_RGBA16F) colorFormat else rgb
        val nextDepth = if (z == GL_NONE) depthFormat else z
        val resize = w != allocatedWidth || h != allocatedHeight
        if (!create && !resize && colorFormat == nextColor && depthFormat == nextDepth) return true
        val bound = glGetInteger(GL_TEXTURE_BINDING_2D)
        try {
            plainUnpack {
                if (nextColor != GL_NONE && (resize || colorFormat != nextColor)) {
                    color = allocate(color, w, h, GL_COLOR_ATTACHMENT0, nextColor, colorFilter)
                }
                if (nextDepth != GL_NONE && (resize || depthFormat != nextDepth)) {
                    depth = allocate(depth, w, h, GL_DEPTH_ATTACHMENT, nextDepth, GL_NEAREST)
                }
            }
        } finally {
            glBindTexture(GL_TEXTURE_2D, bound)
        }
        glDrawBuffer(if (color != 0) GL_COLOR_ATTACHMENT0 else GL_NONE)
        if (glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
            close()
            return false
        }
        allocatedWidth = w
        allocatedHeight = h
        colorFormat = nextColor
        depthFormat = nextDepth
        return true
    }

    private fun allocate(id: Int, w: Int, h: Int, point: Int, format: Int, filter: Int): Int {
        val texture = if (id == 0) glGenTextures() else id
        glBindTexture(GL_TEXTURE_2D, texture)
        val channels = when (format) {
            GL_RGBA8, GL_RGBA16F -> GL_RGBA
            GL_DEPTH24_STENCIL8, GL_DEPTH32F_STENCIL8 -> GL_DEPTH_STENCIL
            else -> GL_DEPTH_COMPONENT
        }
        val type = when (format) {
            GL_RGBA8 -> GL_UNSIGNED_BYTE
            GL_DEPTH24_STENCIL8 -> GL_UNSIGNED_INT_24_8
            GL_DEPTH32F_STENCIL8 -> GL_FLOAT_32_UNSIGNED_INT_24_8_REV
            else -> GL_FLOAT
        }
        glTexImage2D(GL_TEXTURE_2D, 0, format, w, h, 0, channels, type, 0L)
        if (id == 0) {
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filter)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, filter)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
            glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, point, GL_TEXTURE_2D, texture, 0)
        }
        return texture
    }

    private fun releaseColor() {
        if (colorFramebuffer != 0) glDeleteFramebuffers(colorFramebuffer)
        colorFramebuffer = 0
        if (color != 0) GlStateManager._deleteTexture(color)
        color = 0
        colorFormat = GL_NONE
        captured = captured and GL_COLOR_BUFFER_BIT.inv()
        resetFramebuffer()
    }

    private fun releaseDepth() {
        if (depth != 0) GlStateManager._deleteTexture(depth)
        depth = 0
        depthFormat = GL_NONE
        captured = captured and GL_DEPTH_BUFFER_BIT.inv()
        resetFramebuffer()
    }

    private fun resetFramebuffer() {
        if (framebuffer != 0) glDeleteFramebuffers(framebuffer)
        framebuffer = 0
    }

    override fun close() {
        invalidate()
        colorStorage.forget()
        depthStorage.forget()
        releaseColor()
        releaseDepth()
        allocatedWidth = 0
        allocatedHeight = 0
    }

    companion object {
        const val BOTH = GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT
    }
}

/** A depth blit requires the same storage on both sides, including the packed stencil channel. */
internal fun sceneDepthFormat(bits: Int, stencil: Int, type: Int): Int = when {
    bits == 24 && stencil == 8 && type == GL_UNSIGNED_NORMALIZED -> GL_DEPTH24_STENCIL8
    bits == 32 && stencil == 8 && type == GL_FLOAT -> GL_DEPTH32F_STENCIL8
    stencil != 0 -> GL_NONE
    bits == 32 && type == GL_FLOAT -> GL_DEPTH_COMPONENT32F
    type != GL_UNSIGNED_NORMALIZED -> GL_NONE
    bits == 16 -> GL_DEPTH_COMPONENT16
    bits == 24 -> GL_DEPTH_COMPONENT24
    bits == 32 -> GL_DEPTH_COMPONENT32
    else -> GL_NONE
}
