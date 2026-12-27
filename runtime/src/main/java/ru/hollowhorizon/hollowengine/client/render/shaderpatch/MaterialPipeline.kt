package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import ru.hollowhorizon.hollowengine.client.render.lighting.patches.vanillaLighting
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderInput as GraphInput
import ru.hollowhorizon.hollowengine.fabric.internal.rendering.irisInstancing
import ru.hollowhorizon.hollowengine.fabric.internal.rendering.irisMaterial

internal enum class ModelPass(val program: String) {
    OPAQUE("gbuffers_entities"), TRANSLUCENT("gbuffers_entities_translucent"), SHADOW("shadow_entities");

    fun variant(path: String, instanced: Boolean): String {
        val mode = if (instanced) "instanced" else "single"
        return "hollowengine:materials/$program/$mode/${path.replace(':', '/')}"
    }
}

/** Holds accepted host sources for the lifetime of a single pipeline. */
internal class MaterialPipeline(
    private val backend: ShaderBackend,
    private val sources: ShaderSources,
    private val aliases: Map<String, String>,
    private val parents: Map<String, ShaderPatchPlan>,
) {
    private val vanilla = backend == ShaderBackend.VANILLA
    private val programs = if (vanilla) mapOf(ModelPass.OPAQUE to GLTF_ENTITY) else
        ModelPass.entries.filter { it != ModelPass.SHADOW || it.program in aliases }.associateWith { it.program }

    fun plan(path: String, graph: ShaderGraph): ShaderPipelinePlan? {
        if (programs.values.any { it !in aliases }) return null
        val lit = graph.isPrincipled
        val compiled = mutableMapOf<Pair<ShaderGlslVersions, Boolean>, ShaderGraphCode>()
        val shaders = PipelineShaders(aliases.keys)
        shaders.group {
            for ((pass, host) in programs) {
                val shadow = pass == ModelPass.SHADOW
                val material = shaderPatch("hollowengine:surface/${pass.program}", backend) {
                    val program = this.programs.single()
                    val glsl = ShaderGlslVersions(stage(program, ShaderStage.VERTEX).version, stage(program, ShaderStage.FRAGMENT).version)
                    val selected = compiled.getOrPut(glsl to shadow) {
                        ShaderGraphCompiler.compile(graph, modelInputs, linearColor = true, glsl = glsl,
                            requested = if (shadow) coverageOutputs else null)
                    }
                    require(selected.diagnostics.isEmpty()) { selected.diagnostics.joinToString() }
                    materialModule(program, selected)
                    if (vanilla) vanillaMaterial(program, selected, lit) else irisMaterial(program, selected, shadow)
                }
                this[pass.variant(path, false)] = this[host].patch(material)
            }
        }
        shaders.group {
            for (pass in programs.keys) {
                this[pass.variant(path, true)] = this[pass.variant(path, false)].patch(
                    if (vanilla) vanillaInstancing else irisInstancing
                )
            }
        }
        val inherited = if (vanilla && !lit && parents[GLTF_ENTITY]?.accepted == listOf(vanillaLighting)) emptyMap() else parents
        val plan = shaders.plan(backend, sources, aliases, inherited, ShaderPatches.selections, ShaderPatches.disabled)
        for (reason in plan.rejected.values.distinct()) ShaderMaterials.warn(path, "$backend: $reason")
        return plan
    }

    private companion object {
        val coverageOutputs = setOf(SurfaceOutputs.ALPHA, SurfaceOutputs.ALPHA_CLIP, SurfaceOutputs.VERTEX_OFFSET)
        val modelInputs = ShaderTarget.SURFACE.inputs - setOf(
            GraphInput.SCENE_COLOR, GraphInput.SCENE_DEPTH, GraphInput.FRAGMENT_DEPTH, GraphInput.SCREEN_UV
        )
    }
}
