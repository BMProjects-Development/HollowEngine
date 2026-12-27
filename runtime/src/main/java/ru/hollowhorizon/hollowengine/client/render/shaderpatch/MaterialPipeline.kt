package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderInput as GraphInput

enum class ModelPass(val program: String) {
    OPAQUE("gbuffers_entities"), TRANSLUCENT("gbuffers_entities_translucent"), SHADOW("shadow_entities");

    internal fun variant(path: String, instanced: Boolean): String {
        val mode = if (instanced) "instanced" else "single"
        return "hollowengine:materials/$program/$mode/${path.replace(':', '/')}"
    }
}

typealias MaterialPatch = ShaderPatchScope.(program: String, graph: ShaderGraphCode, pass: ModelPass) -> Unit

internal class MaterialRecipe(
    val shading: String,
    val id: String,
    val hosts: Map<ModelPass, String>,
    val instancing: ShaderPatch,
    val replaces: Set<ShaderPatch>,
    val accepts: ((Set<String>) -> Boolean)?,
    val patch: MaterialPatch,
)

/** Registered once per pipeline. A graph change only specializes the affected recipes. */
internal class MaterialPipeline(
    private val backend: ShaderBackend,
    private val sources: ShaderSources,
    private val aliases: Map<String, String>,
    private val parents: Map<String, ShaderPatchPlan>,
    private val recipes: Map<String, List<MaterialRecipe>>,
    private val selections: Map<String, String>,
    private val disabled: Set<String>,
) {
    private val entryCalls = mutableMapOf<String, Set<String>>()

    private fun calls(host: String) = entryCalls.getOrPut(host) {
        val key = StageKey(aliases.getValue(host), ShaderStage.FRAGMENT)
        GlslStage.parse(sources[key], preserveLineDirectives = false)
            .function("main", emptyList()).calls().mapTo(linkedSetOf()) { it.name }
    }

    fun plan(path: String, graph: ShaderGraph): ShaderPipelinePlan? {
        val candidates = recipes[graph.shadingNode?.type] ?: return null
        val compiled = mutableMapOf<Pair<ShaderGlslVersions, Boolean>, ShaderGraphCode>()
        val failures = mutableListOf<String>()
        val matches = candidates.mapNotNull { recipe ->
            try {
                if (recipe.accepts != null && !recipe.accepts(calls(recipe.hosts.getValue(ModelPass.OPAQUE)))) return@mapNotNull null
                val result = specialize(path, graph, recipe, compiled)
                if (result.groups.isNotEmpty()) return@mapNotNull recipe.id to result
                failures += "${recipe.id}: ${result.rejected.values.firstOrNull()}"
            } catch (failure: Exception) {
                failures += "${recipe.id}: ${failure.message}"
            }
            null
        }
        val plan = matches.singleOrNull()?.second
        if (plan == null) {
            val reason = when {
                matches.isNotEmpty() -> "Ambiguous material adapters: " + matches.joinToString { it.first }
                failures.isNotEmpty() -> failures.joinToString()
                else -> "No compatible material adapter"
            }
            ShaderMaterials.warn(path, "$backend: $reason")
        } else {
            for (reason in plan.rejected.values.distinct()) ShaderMaterials.warn(path, "$backend: $reason")
        }
        return plan
    }

    private fun specialize(
        path: String, graph: ShaderGraph, recipe: MaterialRecipe,
        compiled: MutableMap<Pair<ShaderGlslVersions, Boolean>, ShaderGraphCode>,
    ): ShaderPipelinePlan {
        val shaders = PipelineShaders(aliases.keys)
        shaders.group {
            for ((pass, host) in recipe.hosts) {
                val shadow = pass == ModelPass.SHADOW
                val material = shaderPatch("hollowengine:surface/${pass.program}", backend) {
                    val program = programs.single()
                    val glsl = ShaderGlslVersions(stage(program, ShaderStage.VERTEX).version, stage(program, ShaderStage.FRAGMENT).version)
                    val selected = compiled.getOrPut(glsl to shadow) {
                        ShaderGraphCompiler.compile(graph, modelInputs, linearColor = true, glsl = glsl,
                            requested = if (shadow) coverageOutputs else null)
                    }
                    require(selected.diagnostics.isEmpty()) { selected.diagnostics.joinToString() }
                    recipe.patch(this, program, selected, pass)
                }
                this[pass.variant(path, false)] = this[host].patch(material)
            }
        }
        shaders.group {
            for (pass in recipe.hosts.keys) {
                this[pass.variant(path, true)] = this[pass.variant(path, false)].patch(recipe.instancing)
            }
        }
        val inherited = if (recipe.replaces.isEmpty()) parents else buildMap {
            for (host in recipe.hosts.values) {
                val name = aliases.getValue(host)
                parents[name]?.let { put(name, it.replacing(recipe.replaces)) }
            }
        }
        return shaders.plan(backend, sources, aliases, inherited, selections, disabled)
    }

    private companion object {
        val coverageOutputs = setOf(SurfaceOutputs.ALPHA, SurfaceOutputs.ALPHA_CLIP, SurfaceOutputs.VERTEX_OFFSET)
        val modelInputs = ShaderTarget.SURFACE.inputs - setOf(
            GraphInput.SCENE_COLOR, GraphInput.SCENE_DEPTH, GraphInput.FRAGMENT_DEPTH, GraphInput.SCREEN_UV
        )
    }
}
