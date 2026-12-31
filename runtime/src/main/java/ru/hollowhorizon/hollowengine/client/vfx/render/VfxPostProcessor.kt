package ru.hollowhorizon.hollowengine.client.vfx.render

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.ShaderInstance
import org.joml.Matrix4f
import org.lwjgl.opengl.GL33.*
import ru.hollowhorizon.hollowengine.bridge.mixins.client.ShaderInstanceAccessor
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.client.shadergraph.PostRegion
import ru.hollowhorizon.hollowengine.client.shadergraph.bindSource

/** Pair consecutive full overwrites. Each pair ends in the original target without a blit. */
internal inline fun schedulePosts(count: Int, canPair: (Int) -> Boolean, run: (Int, Boolean) -> Unit) {
    var i = 0
    while (i < count) {
        val pair = i + 1 < count && canPair(i) && canPair(i + 1)
        run(i, pair)
        i += if (pair) 2 else 1
    }
}

object VfxPostProcessor {
    private class Pass(val draw: VfxPostDraw, val shader: ShaderInstance) {
        val graph = VfxGraphMaterials.isGraph(draw.shader)
        val mask = sceneSamplerMask((shader as ShaderInstanceAccessor).samplerNames(), graph)
        val readsColor = mask and GL_COLOR_BUFFER_BIT != 0
        val readsDepth = mask and GL_DEPTH_BUFFER_BIT != 0
        val overwrite = readsColor && draw.weight >= 1f &&
                (graph || VfxShaderDeclarations.of(draw.shader)?.fullScreenOverwrite == true)
    }

    fun apply(posts: List<VfxPostDraw>, target: RenderTarget, view: VfxView) {
        if (posts.isEmpty()) return
        val passes = posts.mapNotNull { post ->
            VfxShaders.post(post.shader, target.depthTextureId > 0)?.let { Pass(post, it) }
        }
        if (passes.isEmpty()) return
        val scene = WorldViews.current.sceneTextures
        val main = target === Minecraft.getInstance().mainRenderTarget
        val toScreen = Matrix4f(view.projection).mul(view.modelView)
        val toView = Matrix4f(toScreen).invert()
        val region = PostRegion(target.width.toFloat(), target.height.toFloat())
        val identity = Matrix4f()
        var opaque = main
        var depth = 0
        var scratch = 0

        fun draw(pass: Pass, source: Int) {
            val post = pass.draw
            if (post.weight < 1f) {
                RenderSystem.enableBlend()
                glBlendColor(0f, 0f, 0f, post.weight)
                RenderSystem.blendFunc(GlStateManager.SourceFactor.CONSTANT_ALPHA,
                    GlStateManager.DestFactor.ONE_MINUS_CONSTANT_ALPHA)
            } else RenderSystem.disableBlend()
            VfxScreenQuad.draw(pass.shader) { bound ->
                bound.setSampler("SceneColor", source)
                bound.setSampler("SceneDepth", depth)
                bound.safeGetUniform("ScreenSize").set(target.width.toFloat(), target.height.toFloat())
                if (pass.graph) bound.bindSource(source, target.width, target.height, region, opaque, !main, identity)
                bound.safeGetUniform("SceneProjMat").set(view.projection)
                bound.safeGetUniform("InvViewProjMat").set(toView)
                bound.safeGetUniform("ViewProjMat").set(toScreen)
                bound.safeGetUniform("ViewEye").set(view.eye.x, view.eye.y, view.eye.z)
                val offset = post.offset
                bound.safeGetUniform("NodeOffset").set(offset.x, offset.y, offset.z)
                bound.safeGetUniform("ShaderTime").set(post.time)
                post.uniforms.apply(bound)
            }
            opaque = main && !pass.graph
        }

        fun single(pass: Pass) {
            val mask = if (depth == 0) pass.mask else pass.mask and GL_COLOR_BUFFER_BIT
            if (mask != 0 && !scene.capture(target, mask)) return
            if (pass.readsDepth && depth == 0) depth = scene.depthTexture
            draw(pass, if (pass.readsColor) scene.colorTexture else 0)
        }

        RenderSystem.disableDepthTest()
        RenderSystem.depthMask(false)
        RenderSystem.disableCull()
        try {
            val pairable = passes.size > 1 && target.colorTextureId > 0 && !glIsEnabled(GL_SCISSOR_TEST)
            schedulePosts(passes.size, { pairable && passes[it].overwrite }) { index, pair ->
                val first = passes[index]
                if (!pair) {
                    single(first)
                    return@schedulePosts
                }
                val second = passes[index + 1]
                if (scratch == 0) scratch = scene.postColor(target)
                if (depth == 0 && (first.readsDepth || second.readsDepth) && scene.capture(target, GL_DEPTH_BUFFER_BIT)) {
                    depth = scene.depthTexture
                }
                if (scratch == 0 || depth == 0 && (first.readsDepth || second.readsDepth)) {
                    single(first)
                    single(second)
                } else {
                    scene.bindPostColor()
                    try {
                        draw(first, target.colorTextureId)
                    } finally {
                        target.bindWrite(false)
                    }
                    draw(second, scratch)
                }
            }
        } finally {
            glBlendColor(0f, 0f, 0f, 0f)
            VfxMaterialStates.restore()
        }
    }
}
