package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import com.mojang.blaze3d.shaders.Program
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.renderer.GameRenderer
import net.minecraft.client.renderer.ShaderInstance
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.resources.ResourceProvider
import net.minecraft.util.GsonHelper
import ru.hollowhorizon.hollowengine.bridge.client.LinkedShaderProgram
import ru.hollowhorizon.hollowengine.bridge.client.ShaderBindingHolder
import ru.hollowhorizon.hollowengine.bridge.mixins.client.ShaderInstanceAccessor
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage
import java.util.WeakHashMap

/** Minecraft registers the base programs on the render thread before it publishes the complete shader map. */
internal object VanillaPipelinePrograms {
    private val accepted = WeakHashMap<ShaderInstance, ShaderPatchPlan>()

    fun patch(shader: ShaderInstance): LinkedShaderProgram? {
        if (LinkedShaderPatches.pipelineBindings != null) return null
        val attributes = shader.vertexFormat.elementAttributeNames.withIndex().associate { it.value to it.index }
        val samplers = HostSamplers((shader as ShaderInstanceAccessor).samplerNames().indices.toSet())
        return LinkedShaderPatches.patch(shader.name, shader.id, attributes = attributes, samplers = samplers) {
            accepted[shader] = it
        }
    }

    fun create(renderer: GameRenderer, resources: ResourceProvider, programs: Map<String, ShaderInstance>) {
        val parents = buildMap {
            for ((name, shader) in programs) accepted.remove(shader)?.let { put(name, it) }
        }
        val inputs = programs.mapValues { (name, shader) -> LinkedShaderPatches.sources(name, shader.id) }
        val sources = ShaderSources.lazy(inputs.values.flatMapTo(linkedSetOf()) { it.keys }) { key ->
            parents[key.program]?.changes?.get(key) ?: inputs.getValue(key.program)[key]
        }
        val plan = ShaderPatches.pipeline(ShaderBackend.VANILLA, sources, parents = parents)
        ShaderVariants.install(renderer, plan, ShaderInstance::close) { variant ->
            val shader = compile(resources, variant, sources, programs.getValue(variant.source).vertexFormat)
            val required = variant.plan.resourcesByProgram[variant.source].orEmpty()
            ShaderVariants.link(shader, required, ShaderInstance::close) {
                val locations = (shader as ShaderInstanceAccessor).samplerLocations()
                ShaderBindingTarget(shader as ShaderBindingHolder, HostSamplers.sequential(locations))
            }
        }
    }

    internal fun compile(
        resources: ResourceProvider,
        variant: ShaderVariant,
        sources: ShaderSources,
        format: VertexFormat,
    ): ShaderInstance {
        val source = ResourceLocation.parse(variant.source)
        val descriptor = resources.getResourceOrThrow(source.withPath("shaders/core/${source.path}.json"))
        val json = descriptor.openAsReader().use { GsonHelper.parse(it) }
        val id = ResourceLocation.parse(variant.name)
        val name = "hollowengine_variants/${id.namespace}/${id.path}"
        require(Program.Type.entries.none { name in it.programs }) { "Shader stage already registered: $name" }
        val stages = sources.overlay(variant.plan.changes)
        val vertex = stages[StageKey(variant.source, ShaderStage.VERTEX)]
        val fragment = stages[StageKey(variant.source, ShaderStage.FRAGMENT)]
        json.addProperty("vertex", name)
        json.addProperty("fragment", name)

        val trees = listOf(GlslStage.parse(vertex), GlslStage.parse(fragment))
        json.getAsJsonArray("uniforms")?.asList()?.removeIf { uniform ->
            val symbol = uniform.asJsonObject.get("name").asString
            trees.none { it.references(symbol).isNotEmpty() }
        }
        val provider = GeneratedShaderResources(
            resources, descriptor.source(), name, json.toString(), mapOf("vsh" to vertex, "fsh" to fragment),
        )
        return LinkedShaderPatches.withPipelineBindings(emptyList()) { provider.build(format) }
    }
}
