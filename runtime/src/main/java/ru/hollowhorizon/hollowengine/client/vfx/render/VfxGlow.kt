package ru.hollowhorizon.hollowengine.client.vfx.render

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.renderer.ShaderInstance
import net.minecraft.client.Minecraft
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import org.joml.Matrix4f
import org.joml.Vector3f
import org.lwjgl.opengl.GL33
import org.lwjgl.system.MemoryStack
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.bridge.client.ShaderBindingHolder
import ru.hollowhorizon.hollowengine.client.render.FrameStorage
import ru.hollowhorizon.hollowengine.client.render.RenderManager
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.client.render.plainUnpack
import ru.hollowhorizon.hollowengine.client.shadergraph.drawScreenQuad
import ru.hollowhorizon.hollowengine.fabric.internal.IrisHelper

/** Materials and projected decals share a linear emission mask with ribbons and a single blur chain. */
object VfxGlow {
    private const val DOWNSAMPLE = "hollowengine:vfx/glow/downsample"
    private const val UPSAMPLE = "hollowengine:vfx/glow/upsample"

    private const val MAX_LEVELS = 6
    private const val MIN_LEVEL_SIZE = 8

    /** How much of the coarser level each finer one takes on the way up; more spreads the glow wider. */
    private const val SCATTER = 0.7f

    /** The world and the editor preview draw into targets of different sizes in one frame; both stay. */
    private const val KEPT_CHAINS = 3
    private val transparent = FloatArray(4)

    private val chains = object : LinkedHashMap<Long, GlowChain>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, GlowChain>): Boolean =
            (size > KEPT_CHAINS).also { if (it) eldest.value.delete() }
    }

    private var current: GlowChain? = null
    private val sceneAndGlow = intArrayOf(GL33.GL_COLOR_ATTACHMENT0, GL33.GL_COLOR_ATTACHMENT1)

    private var models: Mask? = null
    private val maxDrawBuffers by lazy(LazyThreadSafetyMode.NONE) { GL33.glGetInteger(GL33.GL_MAX_DRAW_BUFFERS) }

    internal fun selectModelOutput(enabled: Boolean) {
        models?.let { it.select(enabled || it.receivesDecals) }
    }

    private fun key(frame: RenderTarget) = frame.width.toLong() shl 32 or frame.height.toLong()

    private fun chain(frame: RenderTarget): GlowChain {
        val size = key(frame)
        val chain = chains.getOrPut(size) { GlowChain(size, frame.width, frame.height) }
        chain.storage.touch()
        return chain
    }

    internal fun pending(frame: RenderTarget): Boolean = chains[key(frame)]?.pending(frame) == true

    /** Models with their own emission can share the attachment across the whole batch. */
    internal fun collectModels(draw: () -> Unit) {
        val mask = attach(Minecraft.getInstance().mainRenderTarget) ?: return draw()
        models = mask
        try {
            draw()
        } finally {
            models = null
            mask.close()
        }
    }

    /** Bound only on vanilla and Sodium receivers with an explicit second fragment output. */
    internal fun decalOutput(): ShaderBindingHolder.Scoped = object : ShaderBindingHolder.Scoped {
        private var owned: Mask? = null
        private var shared: Mask? = null
        private var protectedMask = -1

        override fun run() {
            val view = WorldViews.current
            val frame = view.sceneLights
            val eligible = view.inLevel && frame != null && !frame.studio && frame.buffers.decals.hasEmission &&
                !RenderManager.isShadowPass && !IrisHelper.shaderPackInUse()
            val batch = models
            if (batch != null && batch.framebuffer == GL33.glGetInteger(GL33.GL_DRAW_FRAMEBUFFER_BINDING)) {
                if (eligible) {
                    shared = batch
                    batch.receivesDecals = true
                }
                return
            }
            if (GL33.glGetInteger(GL33.GL_DRAW_BUFFER1) != GL33.GL_NONE) {
                protectedMask = colorMask()
                setColorMask(0)
            } else if (eligible) {
                owned = attach(Minecraft.getInstance().mainRenderTarget)
            }
        }

        override fun release() {
            if (protectedMask >= 0) setColorMask(protectedMask)
            protectedMask = -1
            shared?.receivesDecals = false
            shared = null
            owned?.close()
            owned = null
        }
    }

    private class Mask(val framebuffer: Int, val texture: Int) : AutoCloseable {
        private var enabled = false
        var receivesDecals = false

        fun select(write: Boolean) {
            if (enabled == write) return
            if (GL33.glGetInteger(GL33.GL_DRAW_FRAMEBUFFER_BINDING) != framebuffer) return
            if (write) GL33.glDrawBuffers(sceneAndGlow) else GL33.glDrawBuffer(GL33.GL_COLOR_ATTACHMENT0)
            enabled = write
        }

        override fun close() {
            val target = GL33.GL_DRAW_FRAMEBUFFER
            val previous = GL33.glGetInteger(GL33.GL_DRAW_FRAMEBUFFER_BINDING)
            if (previous != framebuffer && !GL33.glIsFramebuffer(framebuffer)) return
            if (previous != framebuffer) GlStateManager._glBindFramebuffer(target, framebuffer)
            try {
                if (GL33.glGetFramebufferAttachmentParameteri(target, GL33.GL_COLOR_ATTACHMENT1,
                        GL33.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME) != texture) return
                select(false)
                GL33.glFramebufferTexture2D(target, GL33.GL_COLOR_ATTACHMENT1, GL33.GL_TEXTURE_2D, 0, 0)
            } finally {
                if (previous != framebuffer) GlStateManager._glBindFramebuffer(target, previous)
            }
        }
    }

    private fun attach(frame: RenderTarget): Mask? {
        val target = GL33.GL_DRAW_FRAMEBUFFER
        val extra = GL33.GL_COLOR_ATTACHMENT1
        if (frame.frameBufferId <= 0 || frame.width <= 0 || frame.height <= 0 || frame.depthTextureId <= 0 ||
            GL33.glGetInteger(GL33.GL_DRAW_FRAMEBUFFER_BINDING) != frame.frameBufferId ||
            GL33.glGetInteger(GL33.GL_DRAW_BUFFER0) != GL33.GL_COLOR_ATTACHMENT0 ||
            GL33.glGetFramebufferAttachmentParameteri(target, extra, GL33.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE) != GL33.GL_NONE ||
            (1 until maxDrawBuffers).any { GL33.glGetInteger(GL33.GL_DRAW_BUFFER0 + it) != GL33.GL_NONE }
        ) return null
        val chain = chains[key(frame)]?.also { it.storage.touch() } ?: createChain(frame)
        val mask = Mask(frame.frameBufferId, chain.base.texture)
        GL33.glFramebufferTexture2D(target, extra, GL33.GL_TEXTURE_2D, mask.texture, 0)
        try {
            if (GL33.glCheckFramebufferStatus(target) != GL33.GL_FRAMEBUFFER_COMPLETE) {
                mask.close()
                return null
            }
            mask.select(true)
            if (!chain.pending(frame)) clearMask()
            chain.mark(frame)
            return mask
        } catch (failure: Throwable) {
            mask.close()
            throw failure
        }
    }

    /** The first receiver may already have populated every shader sampler. */
    private fun createChain(frame: RenderTarget): GlowChain {
        val read = GL33.glGetInteger(GL33.GL_READ_FRAMEBUFFER_BINDING)
        val texture = GL33.glGetInteger(GL33.GL_TEXTURE_BINDING_2D)
        return try {
            chain(frame)
        } finally {
            GlStateManager._glBindFramebuffer(GL33.GL_DRAW_FRAMEBUFFER, frame.frameBufferId)
            GlStateManager._glBindFramebuffer(GL33.GL_READ_FRAMEBUFFER, read)
            GlStateManager._bindTexture(texture)
            GL33.glBindTexture(GL33.GL_TEXTURE_2D, texture)
        }
    }

    private fun colorMask(): Int = MemoryStack.stackPush().use { stack ->
        val mask = stack.malloc(4)
        GL33.glGetBooleani_v(GL33.GL_COLOR_WRITEMASK, 1, mask)
        var bits = 0
        for (i in 0..3) if (mask[i].toInt() != 0) bits = bits or (1 shl i)
        bits
    }

    private fun setColorMask(bits: Int) =
        GL33.glColorMaski(1, bits and 1 != 0, bits and 2 != 0, bits and 4 != 0, bits and 8 != 0)

    private fun clearMask() {
        val scissor = GL33.glIsEnabled(GL33.GL_SCISSOR_TEST)
        val mask = colorMask()
        if (scissor) GL33.glDisable(GL33.GL_SCISSOR_TEST)
        try {
            setColorMask(15)
            GL33.glClearBufferfv(GL33.GL_COLOR, 1, transparent)
        } finally {
            setColorMask(mask)
            if (scissor) GL33.glEnable(GL33.GL_SCISSOR_TEST)
        }
    }

    private var warned = false

    internal fun clear() {
        current = null
        chains.values.forEach(GlowChain::delete)
        chains.clear()
    }

    /**
     * Binds the glow surface for [frame], cleared and over its depth. Returns false when that cannot
     * be done, and [frame] is bound again.
     */
    fun begin(frame: RenderTarget): Boolean {
        if (frame.depthTextureId <= 0 || frame.width <= 0 || frame.height <= 0) return false
        val chain = chain(frame)
        chain.base.bind()
        GL33.glFramebufferTexture2D(
            GL33.GL_FRAMEBUFFER, GL33.GL_DEPTH_ATTACHMENT, GL33.GL_TEXTURE_2D, frame.depthTextureId, 0,
        )
        if (GL33.glCheckFramebufferStatus(GL33.GL_FRAMEBUFFER) != GL33.GL_FRAMEBUFFER_COMPLETE) {
            if (!warned) HollowEngine.LOGGER.warn("Effect glow is off: the frame depth cannot be shared")
            warned = true
            detachDepth()
            frame.bindWrite(true)
            return false
        }
        if (!chain.pending(frame)) GL33.glClearBufferfv(GL33.GL_COLOR, 0, transparent)
        chain.consume()
        current = chain
        return true
    }

    /** Blurs what was drawn since [begin] and adds it over [frame], which is bound afterward. */
    fun finish(frame: RenderTarget) {
        val chain = current ?: return
        current = null
        chain.base.bind()
        detachDepth()

        val down = VfxShaders.get(DOWNSAMPLE, DefaultVertexFormat.POSITION_TEX)
        val up = VfxShaders.get(UPSAMPLE, DefaultVertexFormat.POSITION_TEX)
        if (down == null || up == null) {
            frame.bindWrite(true)
            return
        }

        RenderSystem.disableDepthTest()
        RenderSystem.depthMask(false)
        RenderSystem.disableCull()
        try {
            RenderSystem.disableBlend()
            var source = chain.base
            chain.levels.forEachIndexed { index, level ->
                level.bind()
                VfxScreenQuad.draw(down) { shader ->
                    shader.setSampler("Source", source.texture)
                    shader.safeGetUniform("SourceTexel").set(1f / source.width, 1f / source.height)
                    shader.safeGetUniform("FirstPass").set(if (index == 0) 1f else 0f)
                }
                source = level
            }

            RenderSystem.enableBlend()
            GL33.glBlendColor(0f, 0f, 0f, SCATTER)
            RenderSystem.blendFunc(
                GlStateManager.SourceFactor.CONSTANT_ALPHA, GlStateManager.DestFactor.ONE_MINUS_CONSTANT_ALPHA,
            )
            for (index in chain.levels.lastIndex downTo 1) {
                chain.levels[index - 1].bind()
                upsample(up, chain.levels[index])
            }
            GL33.glBlendColor(0f, 0f, 0f, 0f)

            frame.bindWrite(true)
            RenderSystem.blendFunc(GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE)
            upsample(up, chain.levels.firstOrNull() ?: chain.base)
        } finally {
            VfxMaterialStates.restore()
        }
    }

    private fun upsample(shader: ShaderInstance, source: GlowSurface) {
        VfxScreenQuad.draw(shader) { bound ->
            bound.setSampler("Source", source.texture)
            bound.safeGetUniform("SourceTexel").set(1f / source.width, 1f / source.height)
            bound.safeGetUniform("Strength").set(1f)
        }
    }

    /** The depth belongs to the frame, which may be resized or deleted while this is not looking. */
    private fun detachDepth() {
        GL33.glFramebufferTexture2D(GL33.GL_FRAMEBUFFER, GL33.GL_DEPTH_ATTACHMENT, GL33.GL_TEXTURE_2D, 0, 0)
    }

    internal fun <T> levels(width: Int, height: Int, allocate: (Int, Int) -> T): List<T> = buildList {
        var w = width
        var h = height
        repeat(MAX_LEVELS) {
            w /= 2
            h /= 2
            if (w < MIN_LEVEL_SIZE || h < MIN_LEVEL_SIZE) return@buildList
            add(allocate(w, h))
        }
    }

    /** The full-size surface and the halving levels under it, for one size of frame. */
    private class GlowChain(cacheKey: Long, width: Int, height: Int) {
        private var stamp = -1L
        private var target = 0

        fun mark(frame: RenderTarget) {
            stamp = TickHandler.renderFrame
            target = frame.colorTextureId
        }

        fun pending(frame: RenderTarget) = stamp == TickHandler.renderFrame && target == frame.colorTextureId
        fun consume() { stamp = -1L }

        val storage = FrameStorage.Entry {
            chains.remove(cacheKey)
            release()
        }
        val base = GlowSurface(width, height)
        val levels = VfxGlow.levels(width, height, ::GlowSurface)

        fun delete() {
            storage.forget()
            release()
        }

        private fun release() {
            base.delete()
            levels.forEach(GlowSurface::delete)
        }
    }

    /** A half-float color texture and the framebuffer that draws into it. */
    private class GlowSurface(val width: Int, val height: Int) {
        val texture: Int = GlStateManager._genTexture()
        private val framebuffer: Int = GlStateManager.glGenFramebuffers()

        init {
            GlStateManager._bindTexture(texture)
            plainUnpack {
                GlStateManager._texImage2D(
                    GL33.GL_TEXTURE_2D, 0, GL33.GL_RGBA16F, width, height, 0, GL33.GL_RGBA, GL33.GL_FLOAT, null,
                )
            }
            GlStateManager._texParameter(GL33.GL_TEXTURE_2D, GL33.GL_TEXTURE_MIN_FILTER, GL33.GL_LINEAR)
            GlStateManager._texParameter(GL33.GL_TEXTURE_2D, GL33.GL_TEXTURE_MAG_FILTER, GL33.GL_LINEAR)
            GlStateManager._texParameter(GL33.GL_TEXTURE_2D, GL33.GL_TEXTURE_WRAP_S, GL33.GL_CLAMP_TO_EDGE)
            GlStateManager._texParameter(GL33.GL_TEXTURE_2D, GL33.GL_TEXTURE_WRAP_T, GL33.GL_CLAMP_TO_EDGE)
            GlStateManager._glBindFramebuffer(GL33.GL_FRAMEBUFFER, framebuffer)
            GlStateManager._glFramebufferTexture2D(
                GL33.GL_FRAMEBUFFER, GL33.GL_COLOR_ATTACHMENT0, GL33.GL_TEXTURE_2D, texture, 0,
            )
        }

        fun bind() {
            GlStateManager._glBindFramebuffer(GL33.GL_FRAMEBUFFER, framebuffer)
            RenderSystem.viewport(0, 0, width, height)
        }

        fun delete() {
            GlStateManager._deleteTexture(texture)
            GlStateManager._glDeleteFramebuffers(framebuffer)
        }
    }
}

/** A quad over the whole target, for the passes that work on a picture rather than on geometry. */
internal object VfxScreenQuad {
    private val SCREEN = VfxView(Matrix4f(), Matrix4f(), Vector3f(1f, 0f, 0f), Vector3f(0f, 1f, 0f), Vector3f(), 0f)

    fun draw(shader: ShaderInstance, prepare: (ShaderInstance) -> Unit) {
        drawScreenQuad(shader) {
            SCREEN.setDefaultUniforms(it, VertexFormat.Mode.QUADS)
            prepare(it)
        }
    }
}
