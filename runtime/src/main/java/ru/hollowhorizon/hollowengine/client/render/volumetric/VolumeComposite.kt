package ru.hollowhorizon.hollowengine.client.render.volumetric

import com.mojang.blaze3d.pipeline.RenderTarget
import org.joml.Matrix4f
import org.joml.Vector4f
import org.lwjgl.opengl.GL33.*
import org.lwjgl.system.MemoryStack
import ru.hollowhorizon.hollowengine.bridge.client.ShaderBindingHolder
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.*
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage

/** Pack adapters pass the linear scene color and their own opacity reconstruction. */
internal object VolumeComposite {
    private val grid = VolumeSampler("he_FogGrid")
    private val depth = shaderParameter("he_FogDepth", Vector4f::class, false, 1)
    private val range = shaderParameter("he_FogRange", Vector4f::class, false, 1)
    private val inverse = shaderParameter("he_FogUnproject", Matrix4f::class, false, 1)
    private val inputs = arrayOf<ShaderInput>(grid, depth, range, inverse)
    private val binder = ShaderBinder(::link)

    fun declare(scope: ShaderPatchScope, stage: GlslStage) = declare(scope, stage, "composite")

    fun declareHistory(scope: ShaderPatchScope, stage: GlslStage) = declare(scope, stage, "history")

    private fun declare(scope: ShaderPatchScope, stage: GlslStage, source: String) {
        inputs.forEach(scope::resource)
        scope.resource(binder)
        stage.declare(*inputs)
        stage.declare(module(source)) {}
    }

    private fun module(source: String) =
        listOf("depth", "reconstruct", source).joinToString("\n") { shaderSource("volumetric/$it.glsl") }

    private fun link(bindings: ShaderBindings): Runnable {
        val unit = bindings.textureUnit(grid)
        val z = bindings[depth]
        val span = bindings[range]
        val unproject = bindings[inverse]
        return object : ShaderBindingHolder.Scoped {
            var previous = 0
            var sampler = 0
            var bound = 0

            override fun run() {
                release()
                val renderer = WorldViews.current.lightBuffers.volumes
                val id = renderer.texture
                if (id == 0) {
                    glUniform4f(z, 0f, 0f, 0f, 0f)
                    return
                }
                upload(checkNotNull(renderer.grid), z, span, unproject)
                val active = glGetInteger(GL_ACTIVE_TEXTURE)
                glActiveTexture(GL_TEXTURE0 + unit)
                previous = glGetInteger(GL_TEXTURE_BINDING_3D)
                sampler = glGetInteger(GL_SAMPLER_BINDING)
                glBindSampler(unit, 0)
                glBindTexture(GL_TEXTURE_3D, id)
                bound = id
                glActiveTexture(active)
            }

            override fun release() {
                if (bound == 0) return
                val active = glGetInteger(GL_ACTIVE_TEXTURE)
                glActiveTexture(GL_TEXTURE0 + unit)
                if (glGetInteger(GL_TEXTURE_BINDING_3D) == bound) {
                    glBindTexture(GL_TEXTURE_3D, previous)
                    if (sampler != 0 && glGetInteger(GL_SAMPLER_BINDING) == 0) glBindSampler(unit, sampler)
                }
                glActiveTexture(active)
                bound = 0
            }
        }
    }

    private fun upload(layout: FroxelGrid, z: Int, span: Int, unproject: Int) {
        val p = layout.params
        glUniform4f(z, p.x, p.y, p.z, p.w)
        glUniform4f(span, layout.firstLayer.toFloat(), layout.layerLimit.toFloat(), layout.x.toFloat(), layout.y.toFloat())
        MemoryStack.stackPush().use { stack ->
            glUniformMatrix4fv(unproject, false, layout.inverse.get(stack.mallocFloat(16)))
        }
    }

    fun compose(renderer: VolumeRenderer, scene: RenderTarget) {
        val pass = VolumePrograms.builtin("screen") {
            val uniforms = inputs.joinToString("\n") { "uniform ${it.type} ${it.name};" }
            val fragment = """
                #version 330 core
                $uniforms
                uniform sampler2D he_Scene;
                uniform sampler2D he_Depth;
                out vec4 result;
                ${module("composite")}
                void main() {
                    ivec2 pixel = ivec2(gl_FragCoord.xy);
                    vec2 uv = gl_FragCoord.xy / vec2(textureSize(he_Scene, 0));
                    vec4 base = texelFetch(he_Scene, pixel, 0);
                    float d = texelFetch(he_Depth, pixel, 0).r;
                    vec4 fog = he_VolumeAt(uv, d);
                    vec3 linear = pow(max(base.rgb, vec3(0.0)), vec3(2.2));
                    vec3 rgb = pow(max(linear * fog.a + fog.rgb, vec3(0.0)), vec3(1.0 / 2.2));
                    result = vec4(rgb, 1.0 - (1.0 - base.a) * fog.a);
                }
            """.trimIndent()
            VolumeProgram(fragment, geometry = null)
        }
        pass.use()
        upload(checkNotNull(renderer.grid), pass[depth.name], pass[range.name], pass[inverse.name])
        glActiveTexture(GL_TEXTURE0)
        glBindSampler(0, 0)
        glBindTexture(GL_TEXTURE_3D, renderer.texture)
        glUniform1i(pass[grid.name], 0)
        glActiveTexture(GL_TEXTURE1)
        glBindSampler(1, 0)
        glBindTexture(GL_TEXTURE_2D, scene.colorTextureId)
        glUniform1i(pass["he_Scene"], 1)
        glActiveTexture(GL_TEXTURE2)
        glBindSampler(2, 0)
        glBindTexture(GL_TEXTURE_2D, scene.depthTextureId)
        glUniform1i(pass["he_Depth"], 2)
        glDrawArrays(GL_TRIANGLES, 0, 3)
    }
}
