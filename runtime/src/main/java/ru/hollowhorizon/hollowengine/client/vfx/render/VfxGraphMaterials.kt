package ru.hollowhorizon.hollowengine.client.vfx.render

import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.renderer.ShaderInstance
import ru.hollowhorizon.hollowengine.client.shadergraph.*

/**
 * Kinds of surface an effect draws, each with the vertex layout its programs read and the
 * template a material graph is put into for it.
 */
enum class VfxSurface(val format: VertexFormat, internal val template: ShaderGraphTemplate) {
    /** Billboards and other planes, one instanced quad per particle. */
    PLANE(DefaultVertexFormat.POSITION_TEX, ShaderGraphTemplates.PARTICLE),

    /** The built-in meshes, instanced. */
    MESH(DefaultVertexFormat.POSITION_TEX, ShaderGraphTemplates.MESH),

    /** Trails and beams, built every frame in the vanilla particle format. */
    RIBBON(DefaultVertexFormat.PARTICLE, ShaderGraphTemplates.RIBBON),
}

/**
 * Materials made in the shader graph editor, as effects use them: a material or a post effect names
 * one by its location, `namespace:materials/fire.material`, where it would name a core shader.
 */
object VfxGraphMaterials {
    fun isGraph(location: String?) = location != null && ShaderMaterials.isGraph(location)
    fun locationOf(path: String) = ShaderMaterials.locationOf(path)

    /** What an effect gives values to: a uniform per number or vector property, a sampler per texture. */
    fun declaration(graph: ShaderGraph): VfxShaderDeclaration {
        val textures = graph.properties.filter { it.type == ShaderType.TEXTURE }
        val uniforms = graph.properties.filter { it.type.isVector }.map { property ->
            VfxShaderUniform(property.name, "float", property.type.width, property.defaults().toFloatArray())
        }
        return VfxShaderDeclaration(
            uniforms = uniforms,
            samplers = textures.map { it.name },
            drawsGlow = graph.target == ShaderTarget.SURFACE,
            glslNames = graph.properties.associate { it.name to propertyUniform(it.name) },
            samplerDefaults = textures.filter { it.texture.isNotBlank() }.associate { it.name to it.texture },
            target = graph.target,
        )
    }

    fun program(location: String, surface: VfxSurface): ShaderInstance? =
        ShaderMaterials.program(location, ShaderTarget.SURFACE, surface.name) { graph, code ->
            build(location, graph, code, surface)
        }

    fun emits(location: String?): Boolean = location != null && isGraph(location) &&
        ShaderMaterials.code(location)?.linkedOutputs?.contains(SurfaceOutputs.EMISSION) == true

    private fun build(
        location: String,
        graph: ShaderGraph,
        code: ShaderGraphCode,
        surface: VfxSurface,
    ): ShaderInstance? {
        if (code.outputs.isEmpty()) return null
        val sources = ShaderGraphTemplates.surface(code, surface.template)
        val name = ShaderMaterials.programName(location, surface.name)
        val stage = ShaderGraphPrograms.stage(name)
        val json = ShaderGraphPrograms.json(
            vertex = stage,
            fragment = stage,
            attributes = surface.format.elementAttributeNames,
            samplers = listOf(
                "Sampler0", "Sampler2", "SceneDepth", "SceneColor"
            ) + ShaderGraphPrograms.propertySamplers(graph.properties),
            uniforms = uniforms(surface) + ShaderGraphPrograms.propertyUniforms(graph.properties),
        )
        return ShaderGraphPrograms.create(
            name, json, mapOf("vsh" to sources.vertex, "fsh" to sources.fragment), surface.format, code.constants
        ).getOrNull()
    }

    /** What the renderer of [surface] sets on its programs, as the engine's own program for it declares. */
    private fun uniforms(surface: VfxSurface): List<ShaderGraphUniform> {
        val common = listOf(
            ShaderGraphUniform("ModelViewMat", "matrix4x4", Identity),
            ShaderGraphUniform("ProjMat", "matrix4x4", Identity),
            ShaderGraphUniform("ColorModulator", "float", listOf(1f, 1f, 1f, 1f)),
            ShaderGraphUniform("FogStart", "float", listOf(0f)),
            ShaderGraphUniform("FogEnd", "float", listOf(1f)),
            ShaderGraphUniform("FogShape", "int", listOf(0f)),
            ShaderGraphUniform("ShaderTime", "float", listOf(0f)),
            ShaderGraphUniform("ScreenSize", "float", listOf(1f, 1f)),
            ShaderGraphUniform("GlowPass", "float", listOf(0f)),
        )
        val perDraw = listOf(
            ShaderGraphUniform("BlendMode", "float", listOf(0f)),
            ShaderGraphUniform("Softness", "float", listOf(0f)),
            ShaderGraphUniform("Glow", "float", listOf(0f)),
        )
        return common + when (surface) {
            VfxSurface.PLANE -> listOf(ShaderGraphUniform("AlphaCutoff", "float", listOf(0.01f)))
            VfxSurface.MESH -> perDraw + ShaderGraphUniform("Shaded", "float", listOf(0f))
            VfxSurface.RIBBON -> perDraw
        }
    }

    private val Identity = listOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
}
