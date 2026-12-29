package ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr

import org.joml.Vector4f
import org.lwjgl.opengl.GL33.*
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.LinkedShaderPatches
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.MaterialBindings
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.MaterialWriter
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderBindings
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderResource
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.requireLinkedProgram
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.textures.BakeChannel

/** Evaluate the surface on a UV plane. Only view-independent outputs can be shared across consumers. */
internal class MaterialBakeShader(graph: ShaderGraph) {
    val code: ShaderGraphCode
    val fragment: String
    private val textures = mutableMapOf<Int, Int>()
    private val bindings = MaterialBindings { unit, texture -> textures[unit] = texture }
    private val resources: List<ShaderResource>

    init {
        require(graph.target == ShaderTarget.SURFACE) { "Expected a surface graph" }
        val outputs = setOf(SurfaceOutputs.COLOR, SurfaceOutputs.ALPHA, SurfaceOutputs.ALPHA_CLIP,
            SurfaceOutputs.EMISSION, ModelProperties.ROUGHNESS, ModelProperties.METALLIC, "Normal")
        val inputs = ShaderTarget.SURFACE.inputs - setOf(ShaderInput.SCENE_COLOR, ShaderInput.SCENE_DEPTH,
            ShaderInput.FRAGMENT_DEPTH)
        code = ShaderGraphCompiler.compile(graph, inputs, requested = outputs, linearColor = true)
        require(code.diagnostics.isEmpty()) { code.diagnostics.joinToString() }
        require(code.shading != null) { "Missing material surface" }
        bindings.properties(code)
        bindings.sampler("Sampler0", ModelProperties.ALBEDO)
        bindings.uniform<Vector4f>("he_Tint") { location, material ->
            val color = material.color
            glUniform4f(location, color.r, color.g, color.b, color.a)
        }
        val body = code.materialFragment(ShaderGlslVersions.DEFAULT, bindings, "vec3(0.0, 0.0, 1.0)", "sg_texture_uv")
        val inputsToBind = bindings.standaloneInputs()
        resources = inputsToBind.toList() + bindings
        fragment = buildString {
            appendLine("#version ${ShaderGlslVersions.DEFAULT}")
            appendLine("in vec2 sg_screen_uv;")
            for (input in inputsToBind) appendLine("uniform ${input.type} ${input.name};")
            for (channel in BakeChannel.entries) appendLine("out vec4 ${channel.symbol};")
            if (ShaderLibrary.SRGB !in code.fragmentLibraries) appendLine(ShaderLibrary.SRGB.code)
            if (ShaderInput.FRAME_UV in code.inputs) appendLine("vec2 sg_frame_uv(vec2 uv) { return uv; }")
            appendLine(body)
            appendLine("""
                void main() {
                    vec2 uv = sg_screen_uv;
                    vec3 local = vec3(uv * 2.0 - 1.0, 0.0);
                    HeSurface s = he_EvaluateMaterial(uv, texture(Sampler0, uv), he_Tint,
                        vec3(local.xy, -1.0), vec3(0.0, 0.0, 1.0), local, Sampler0);
                    float alpha = s.alpha < s.cutoff ? 0.0 : clamp(s.alpha, 0.0, 1.0);
                    vec3 n = dot(s.normal, s.normal) > 0.0 ? normalize(s.normal) : vec3(0.0, 0.0, 1.0);
                    ${BakeChannel.COLOR.symbol} = sg_encode_tint(vec4(s.baseColor, alpha));
                    ${BakeChannel.NORMAL.symbol} = vec4(n * 0.5 + 0.5, 1.0);
                    ${BakeChannel.SURFACE.symbol} = vec4(s.roughness, s.metallic, 0.0, 1.0);
                    ${BakeChannel.EMISSION.symbol} = vec4(max(s.emission, vec3(0.0)), 1.0);
                }
            """.trimIndent())
        }
    }

    fun link(): MaterialBakeProgram {
        val program = glCreateProgram()
        check(program != 0) { "Could not create material bake program" }
        try {
            LinkedShaderPatches.compileStage(program, GL_VERTEX_SHADER, vertex)
            LinkedShaderPatches.compileStage(program, GL_FRAGMENT_SHADER, fragment)
            for (channel in BakeChannel.entries) glBindFragDataLocation(program, channel.ordinal, channel.symbol)
            glLinkProgram(program)
            requireLinkedProgram(program)
            val linked = ShaderBindings.resolve(program, resources)
            return MaterialBakeProgram(program, code, bindings.link(linked), linked.updates(resources), textures)
        } catch (failure: Throwable) {
            glDeleteProgram(program)
            throw failure
        }
    }

    private companion object {
        val vertex = """
            #version ${ShaderGlslVersions.DEFAULT}
            out vec2 sg_screen_uv;
            void main() {
                sg_screen_uv = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                gl_Position = vec4(sg_screen_uv * 2.0 - 1.0, 0.0, 1.0);
            }
        """.trimIndent()
    }
}

internal class MaterialBakeProgram(
    private val id: Int,
    val code: ShaderGraphCode,
    private val writer: MaterialWriter,
    private val update: Runnable?,
    private val textures: Map<Int, Int>,
) : AutoCloseable {
    fun draw(material: PbrMaterial) {
        glUseProgram(id)
        update?.run()
        writer.scoped {
            writer.write(material)
            for ((unit, texture) in textures) {
                glActiveTexture(GL_TEXTURE0 + unit)
                glBindTexture(GL_TEXTURE_2D, texture)
            }
            glDrawArrays(GL_TRIANGLES, 0, 3)
        }
    }

    override fun close() = glDeleteProgram(id)
}
