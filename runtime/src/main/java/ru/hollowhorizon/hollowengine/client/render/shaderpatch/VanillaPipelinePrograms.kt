package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.shaders.Program
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.renderer.GameRenderer
import net.minecraft.client.renderer.ShaderInstance
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.resources.ResourceProvider
import net.minecraft.util.GsonHelper
import org.lwjgl.opengl.GL13
import ru.hollowhorizon.hollowengine.bridge.client.LinkedShaderProgram
import ru.hollowhorizon.hollowengine.bridge.client.ShaderBindingHolder
import ru.hollowhorizon.hollowengine.bridge.mixins.client.ShaderInstanceAccessor
import java.util.WeakHashMap

/** Minecraft registers the base programs on the render thread before it publishes the complete shader map. */
internal object VanillaPipelinePrograms {
    private var generation = 0L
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
        val materials = MaterialPipeline(ShaderBackend.VANILLA, sources, sources.programs.associateWith { it }, parents)
        ShaderVariants.install(renderer, plan, materials, ShaderInstance::close) { variant ->
            val shader = compile(resources, variant, sources, programs.getValue(variant.source).vertexFormat)
            val required = variant.plan.resourcesByProgram[variant.source].orEmpty()
            ShaderVariants.link(shader, required, ShaderInstance::close) {
                val host = shader as ShaderInstanceAccessor
                val samplers = if (variant.source == GLTF_ENTITY) {
                    modelSamplers(host.samplerNames(), host.samplerLocations())
                } else HostSamplers.sequential(host.samplerLocations())
                ShaderBindingTarget(shader as ShaderBindingHolder, samplers)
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
        val name = "hollowengine_variants/${id.namespace}/${id.path}_${generation++}"
        require(Program.Type.entries.none { name in it.programs }) { "Shader stage already registered: $name" }
        val stages = sources.overlay(variant.plan.changes)
        val vertex = stages[StageKey(variant.source, ShaderStage.VERTEX)]
        val fragment = stages[StageKey(variant.source, ShaderStage.FRAGMENT)]
        json.addProperty("vertex", name)
        json.addProperty("fragment", name)

        val provider = GeneratedShaderResources(
            resources, descriptor.source(), name, json.toString(), mapOf("vsh" to vertex, "fsh" to fragment),
        )
        return provider.build(format)
    }
}

/** Minecraft compacts its active sampler list. A constant albedo must not move overlay to the material texture unit. */
internal fun modelSamplers(names: List<String>, locations: List<Int>): HostSamplers {
    val channels = listOf("Sampler0", "Sampler1", "Sampler2")
    val units = channels.indices.toSet()
    val remap = mutableMapOf<Int, Int>()
    val assignments = locations.withIndex().associate { (index, location) ->
        val channel = channels.indexOf(names[index])
        require(channel >= 0 || index !in units) { "Sampler ${names[index]} conflicts with a model texture unit" }
        if (channel >= 0 && channel != index) remap[location] = channel
        location to if (channel < 0) index else channel
    }
    val apply = if (remap.isEmpty()) null else Runnable {
        val active = GlStateManager._getActiveTexture()
        try {
            for ((location, channel) in remap) {
                RenderSystem.glUniform1i(location, channel)
                RenderSystem.activeTexture(GL13.GL_TEXTURE0 + channel)
                RenderSystem.bindTexture(RenderSystem.getShaderTexture(channel))
            }
        } finally {
            RenderSystem.activeTexture(active)
        }
    }
    return HostSamplers(units, assignments, apply)
}
