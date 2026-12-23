package ru.hollowhorizon.hollowengine.fabric.internal.rendering

import com.mojang.blaze3d.pipeline.RenderTarget as Output
import com.mojang.blaze3d.platform.GlStateManager
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap
import net.irisshaders.iris.gl.texture.InternalTextureFormat
import net.irisshaders.iris.targets.Blaze3dRenderTargetExt
import net.irisshaders.iris.targets.DepthTexture
import net.irisshaders.iris.targets.RenderTarget
import ru.hollowhorizon.hollowengine.bridge.client.IrisViewUniforms
import ru.hollowhorizon.hollowengine.fabric.internal.accessors.IrisRenderingPipelineAccessor
import ru.hollowhorizon.hollowengine.fabric.internal.accessors.IrisTargetAccess

/** Owns only the auxiliary attachments. Iris retains ownership of every original player texture. */
internal class IrisTargetHistory(
    private val pipeline: IrisRenderingPipelineAccessor, output: Output,
) : AutoCloseable {
    val uniforms = IrisViewUniforms()
    private val size = Size(pipeline, output.width, output.height)
    private val targets = pipeline.`hollowengine$renderTargets`()
    private val access = targets as IrisTargetAccess
    private val live = access.`hollowengine$targets`()
    private val finalPass = pipeline.`hollowengine$finalPass`() as IrisTargetAccess.FinalPass
    private val center = pipeline.`hollowengine$centerDepth`()
    private val centerAccess = center as IrisTargetAccess.CenterDepth
    private val replacements = Int2IntOpenHashMap()
    private val framebuffers = IrisViewFramebuffers(access)
    private val depth = output.depthTextureId
    private val depthVersion = (output as Blaze3dRenderTargetExt).`iris$getDepthBufferVersion`()
    private val storage = scratch.acquire(size)
    private val colors = storage.colors.copyOf()
    private val centerTexture = GlStateManager._genTexture()
    private var rendered = false

    private var player: Output? = null
    private var playerWidth = 0
    private var playerHeight = 0
    private var playerCenter = 0
    private var playerSampled = false
    private var playerClear = false

    init {
        try {
            center.setupColorTexture(centerTexture, InternalTextureFormat.R32F)
            for (index in live.indices) {
                val template = live[index] ?: continue
                if (colors[index] == null) colors[index] = size.create(index, template)
            }
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    fun matches(output: Output) = size.width == output.width && size.height == output.height &&
            depth == output.depthTextureId && depthVersion == (output as Blaze3dRenderTargetExt).`iris$getDepthBufferVersion`()

    fun bind(main: Output, output: Output): Boolean {
        check(player == null)
        playerWidth = targets.currentWidth
        playerHeight = targets.currentHeight
        playerCenter = center.centerDepthTexture
        playerSampled = centerAccess.`hollowengine$sampled`()
        playerClear = targets.isFullClearRequired
        player = main
        return exchange(output, size.width, size.height, storage.translucent.textureId, storage.hand.textureId,
            centerTexture, rendered, !rendered)
    }

    fun finish() {
        rendered = true
    }

    fun restore() {
        val main = player ?: return
        player = null
        exchange(main, playerWidth, playerHeight, 0, 0, playerCenter, playerSampled, playerClear)
    }

    private fun exchange(
        output: Output, width: Int, height: Int, translucent: Int, hand: Int,
        centerId: Int, sampled: Boolean, clear: Boolean,
    ): Boolean {
        val resized = width != targets.currentWidth || height != targets.currentHeight
        replacements.clear()
        for (index in live.indices) {
            val previous = live[index] ?: continue
            val next = colors[index] ?: Size(pipeline, width, height).create(index, previous)
            replacements.put(previous.mainTexture, next.mainTexture)
            replacements.put(previous.altTexture, next.altTexture)
            live[index] = next
            colors[index] = previous
        }
        val version = output as Blaze3dRenderTargetExt
        access.`hollowengine$layout`(width, height, output.depthTextureId, version.`iris$getDepthBufferVersion`(),
            translucent, hand, clear)
        if (hand == 0) framebuffers.unbind(replacements, output.depthTextureId)
        else if (!framebuffers.bind(replacements)) return false
        if (resized) pipeline.`hollowengine$refreshSizes`()
        finalPass.`hollowengine$refreshTargets`(targets, output.colorTextureId, version.`iris$getColorBufferVersion`())
        centerAccess.`hollowengine$selectHistory`(centerId, sampled)
        return true
    }

    override fun close() {
        restore()
        framebuffers.close()
        for (index in colors.indices) {
            if (storage.colors[index] == null) colors[index]?.destroy()
        }
        GlStateManager._deleteTexture(centerTexture)
        scratch.release(size)
    }

    private data class Size(val pipeline: IrisRenderingPipelineAccessor, val width: Int, val height: Int) {
        fun create(index: Int, template: RenderTarget): RenderTarget {
            val dimensions = pipeline.programSet.packDirectives.getTextureScaleOverride(index, width, height)
            return RenderTarget.builder()
                .setDimensions(dimensions.x, dimensions.y)
                .setName("view colortex$index")
                .setInternalFormat(template.internalFormat)
                .setPixelFormat(template.internalFormat.pixelFormat)
                .build()
        }
    }

    /** Clearing targets and the two depth copies are overwritten within the pass. */
    private class Scratch(size: Size) : AutoCloseable {
        private val access = size.pipeline.`hollowengine$renderTargets`() as IrisTargetAccess
        private val format = access.`hollowengine$depthFormat`()
        val translucent = DepthTexture("view depthtex1", size.width, size.height, format)
        val hand = DepthTexture("view depthtex2", size.width, size.height, format)
        val colors = arrayOfNulls<RenderTarget>(access.`hollowengine$targets`().size)

        init {
            val settings = size.pipeline.programSet.packDirectives.renderTargetDirectives.renderTargetSettings
            try {
                for ((index, template) in access.`hollowengine$targets`().withIndex()) {
                    if (template != null && settings[index]?.shouldClear() == true) {
                        colors[index] = size.create(index, template)
                    }
                }
            } catch (failure: Throwable) {
                close()
                throw failure
            }
        }

        override fun close() {
            colors.forEach { it?.destroy() }
            hand.destroy()
            translucent.destroy()
        }
    }

    companion object {
        private val scratch = IrisViewBanks<Size, Scratch>(::Scratch)
    }
}
