package ru.hollowhorizon.hollowengine.client.vfx.render

import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.renderer.ShaderInstance
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.render.lighting.LocalLightInputs
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderBindings
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr.EffectSurface
import ru.hollowhorizon.hollowengine.bridge.client.ShaderBindingHolder
import ru.hollowhorizon.hollowengine.common.models.DEFAULT_MODEL_MATERIAL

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

    internal fun accepts(location: String, target: ShaderTarget): Boolean {
        if (target == ShaderTarget.FUNCTION || !ShaderMaterials.isGraph(location, target)) return false
        val code = ShaderMaterials.inspect(location) ?: return false
        return if (target == ShaderTarget.POST) code.diagnostics.isEmpty() else accepts(code)
    }

    /** What an effect gives values to: a uniform per number or vector property, a sampler per texture. */
    fun declaration(graph: ShaderGraph, code: ShaderGraphCode? = null): VfxShaderDeclaration {
        val properties = if (code == null) graph.properties else EffectSurface.parameters(graph, code)
        val textures = properties.filter { it.type == ShaderType.TEXTURE }
        val uniforms = properties.filter { it.type.isVector }.map { property ->
            VfxShaderUniform(property.name, "float", property.type.width, property.defaults().toFloatArray())
        }
        return VfxShaderDeclaration(
            uniforms = uniforms,
            samplers = textures.map { it.name },
            drawsGlow = graph.target == ShaderTarget.SURFACE,
            glslNames = properties.associate { it.name to propertyUniform(it.name) },
            samplerDefaults = textures.filter { it.texture.isNotBlank() }.associate { it.name to it.texture },
            target = graph.target,
        )
    }

    internal fun accepts(code: ShaderGraphCode): Boolean = code.diagnostics.isEmpty() &&
        (code.shading == ShaderNodeLibrary.UNLIT || code.shading == ShaderNodeLibrary.PRINCIPLED) &&
                ShaderGraphTemplates.particleInputs.containsAll(code.inputs)

    internal fun engine(surface: VfxSurface): ShaderInstance? = program(DEFAULT_MODEL_MATERIAL, surface, builtin = true)

    fun program(location: String, surface: VfxSurface): ShaderInstance? = program(location, surface, builtin = false)

    private fun program(location: String, surface: VfxSurface, builtin: Boolean): ShaderInstance? {
        val variant = if (builtin) "default_${surface.name}" else surface.name
        return ShaderMaterials.program(location, ShaderTarget.SURFACE, variant) { graph, inspected ->
            require(accepts(inspected)) { "Unsupported effect surface" }
            val code = if (inspected.shading == ShaderNodeLibrary.PRINCIPLED)
                ShaderGraphCompiler.compile(graph, surface.template.available, linearColor = true) else inspected
            require(accepts(code)) { code.diagnostics.joinToString() }
            val properties = if (builtin) code.properties else EffectSurface.parameters(graph, code)
            build(location, code, surface, properties, variant)
        }
    }

    internal fun emits(location: String, uniforms: VfxUniformValues?): Boolean {
        val code = ShaderMaterials.code(location) ?: return false
        if (SurfaceOutputs.EMISSION !in code.linkedOutputs || !accepts(code)) return false
        if (code.directInputs[SurfaceOutputs.EMISSION] != ShaderInput.BASE_EMISSION) return true
        return uniforms?.emits() == true
    }

    private fun build(
        location: String,
        code: ShaderGraphCode,
        surface: VfxSurface,
        properties: List<ShaderGraphProperty>,
        variant: String,
    ): ShaderInstance? {
        if (code.outputs.isEmpty()) return null
        val sources = ShaderGraphTemplates.surface(code, surface.template, properties)
        val name = ShaderMaterials.programName(location, variant)
        val stage = ShaderGraphPrograms.stage(name)
        val json = ShaderGraphPrograms.json(
            vertex = stage,
            fragment = stage,
            attributes = surface.format.elementAttributeNames,
            samplers = listOf(
                "Sampler0", "Sampler2", "SceneDepth", "SceneColor"
            ) + ShaderGraphPrograms.propertySamplers(properties),
            uniforms = uniforms(surface) + ShaderGraphPrograms.propertyUniforms(properties),
        )
        return ShaderGraphPrograms.create(
            name, json, mapOf("vsh" to sources.vertex, "fsh" to sources.fragment), surface.format
        ).getOrNull()?.also { shader ->
            if (code.shading == ShaderNodeLibrary.PRINCIPLED) {
                try {
                    val bindings = ShaderBindings.resolve(shader.id, LocalLightInputs.inputs.asList())
                    (shader as ShaderBindingHolder).`hollowengine$setBindings`(LocalLightInputs.link(bindings))
                } catch (failure: Exception) {
                    shader.close()
                    throw failure
                }
            }
        }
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
            ShaderGraphUniform("HdrTarget", "float", listOf(0f)),
            ShaderGraphUniform("WorldLit", "float", listOf(0f)),
            ShaderGraphUniform("GlowPass", "float", listOf(0f)),
            ShaderGraphUniform("AlphaCutoff", "float", listOf(0.5f, 0.01f)),
        )
        val perDraw = listOf(
            ShaderGraphUniform("BlendMode", "float", listOf(0f)),
            ShaderGraphUniform("Softness", "float", listOf(0f)),
            ShaderGraphUniform("Glow", "float", listOf(0f)),
        )
        return common + when (surface) {
            VfxSurface.PLANE -> emptyList()
            VfxSurface.MESH -> perDraw + ShaderGraphUniform("Shaded", "float", listOf(0f))
            VfxSurface.RIBBON -> perDraw
        }
    }

    private val Identity = listOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
}
