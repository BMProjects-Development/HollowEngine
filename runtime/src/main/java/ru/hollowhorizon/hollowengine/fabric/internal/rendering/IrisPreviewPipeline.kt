package ru.hollowhorizon.hollowengine.fabric.internal.rendering

import com.mojang.blaze3d.pipeline.RenderTarget
import net.irisshaders.iris.gl.texture.DepthBufferFormat
import net.irisshaders.iris.gui.option.IrisVideoSettings
import net.irisshaders.iris.pathways.colorspace.ColorSpace
import net.irisshaders.iris.pbr.TextureInfoCache
import net.irisshaders.iris.pipeline.IrisRenderingPipeline
import net.irisshaders.iris.shaderpack.programs.ProgramSet
import ru.hollowhorizon.hollowengine.LOGGER
import ru.hollowhorizon.hollowengine.bridge.client.IrisPreviewScope
import ru.hollowhorizon.hollowengine.fabric.internal.IrisHelper
import ru.hollowhorizon.hollowengine.fabric.internal.accessors.IrisRenderingPipelineAccessor
import ru.hollowhorizon.hollowengine.fabric.internal.accessors.IrisTargetAccess

/** Borrow the player's programs, or own a separate pipeline if the pack has non-local state. */
internal class IrisPreviewPipeline : AutoCloseable {
    private var source: IrisRenderingPipeline? = null
    private var dedicated: IrisRenderingPipeline? = null
    private var history: IrisTargetHistory? = null
    private var restriction: String? = null

    fun prepare(output: RenderTarget) {
        if (!IrisHelper.hasIris) return
        val current = IrisHelper.currentPipeline() as? IrisRenderingPipeline ?: return close()
        val accessor = current as IrisRenderingPipelineAccessor
        if (source !== current) {
            close()
            source = current
            restriction = if (enabled) accessor.programSet.sharingRestriction() else "disabled by configuration"
        }
        val reason = restriction ?: accessor.formatRestriction(output)
        if (reason == null) {
            IrisInstancingPrograms.prepare(current)
            releaseDedicated()
            if (history?.matches(output) == false) {
                history?.close()
                history = null
            }
        } else {
            history?.close()
            history = null
            val view = dedicated ?: createDedicated(accessor, reason)
            (view as IrisRenderingPipelineAccessor).`hollowengine$inheritBlockIds`(accessor)
        }
    }

    private fun createDedicated(source: IrisRenderingPipelineAccessor, reason: String): IrisRenderingPipeline {
        LOGGER.info("Using a dedicated Iris pipeline for a camera ({})", reason)
        try {
            return IrisRenderingPipeline(source.programSet).also { dedicated = it }
        } finally {
            source.`hollowengine$bindStorage`()
        }
    }

    fun bind(main: RenderTarget, output: RenderTarget) {
        prepare(output)
        val current = source ?: return
        if (dedicated == null) {
            val view = history ?: IrisTargetHistory(current as IrisRenderingPipelineAccessor, output).also { history = it }
            if (view.bind(main, output)) {
                IrisPreviewScope.bind(current, view.uniforms)
                return
            }
            view.restore()
            restriction = "unsupported framebuffer layout"
            prepare(output)
        }
        val own = checkNotNull(dedicated)
        (own as IrisRenderingPipelineAccessor).`hollowengine$bindStorage`()
        IrisPreviewScope.bind(own, null)
    }

    fun unbind() {
        if (source == null) return
        try {
            IrisPreviewScope.clear()
        } finally {
            history?.restore()
        }
        dedicated?.let {
            val player = source as IrisRenderingPipelineAccessor
            player.`hollowengine$bindStorage`()
            player.`hollowengine$inheritBlockIds`(it as IrisRenderingPipelineAccessor)
        }
    }

    fun finish() {
        (dedicated ?: source)?.finalizeGameRendering()
        history?.finish()
    }

    private fun releaseDedicated() {
        val view = dedicated ?: return
        dedicated = null
        try {
            IrisInstancingPrograms.forget(view)
            view.destroy()
        } finally {
            val active = IrisHelper.currentPipeline() as? IrisRenderingPipelineAccessor
            active?.`hollowengine$bindStorage`()
        }
    }

    override fun close() {
        history?.close()
        history = null
        releaseDedicated()
        source = null
    }

    companion object {
        val active get() = IrisHelper.hasIris && IrisHelper.currentPipeline() is IrisRenderingPipeline
        val enabled = System.getProperty("hollowengine.iris.sharedViews", "true").toBoolean()

        fun preparePlayer() {
            if (!IrisHelper.hasIris) return
            val pipeline = IrisHelper.currentPipeline() as? IrisRenderingPipeline ?: return
            IrisInstancingPrograms.prepare(pipeline)
        }

        private fun IrisRenderingPipelineAccessor.formatRestriction(output: RenderTarget): String? {
            if (IrisVideoSettings.colorSpace != ColorSpace.SRGB && !programSet.packDirectives.supportsColorCorrection()) {
                return "external color conversion"
            }
            val format = TextureInfoCache.INSTANCE.getInfo(output.depthTextureId).internalFormat
            val playerDepth = (`hollowengine$renderTargets`() as IrisTargetAccess).`hollowengine$depthFormat`()
            return if (DepthBufferFormat.fromGlEnumOrDefault(format) == playerDepth) null else "different depth format"
        }

        private fun ProgramSet.sharingRestriction(): String? = when {
            pack.bufferObjects.isNotEmpty() -> "shader storage buffers"
            pack.irisCustomImages.isNotEmpty() -> "custom images"
            setup.any { it != null } -> "setup compute shaders"
            shadowCompute.any { it != null } -> "shadow compute shaders"
            packDirectives.shadowDirectives.colorSamplingSettings.values.any { !it.clear } -> "persistent shadow colors"
            else -> null
        }
    }
}
