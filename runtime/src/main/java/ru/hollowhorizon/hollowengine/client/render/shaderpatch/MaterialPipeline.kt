package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import ru.hollowhorizon.hollowengine.LOGGER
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
    override val id: String,
    val hosts: Map<ModelPass, String>,
    val instancing: ShaderPatch,
    val replaces: Set<ShaderPatch>,
    val accepts: ((Set<String>) -> Boolean)?,
    override val supersedes: Set<String>,
    val patch: MaterialPatch,
) : ShaderProvider {
    override val provides = setOf(shading)
}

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

    fun plan(path: String, graph: ShaderGraph): ShaderPipelinePlan? = resolve(path, graph, {}) { it }

    fun <T : Any> link(
        path: String, graph: ShaderGraph, discard: (T) -> Unit, compile: (ShaderVariant) -> T,
    ): Map<String, T> = resolve(path, graph, { linked: Map<String, T> ->
        for ((name, program) in linked) {
            try {
                discard(program)
            } catch (failure: Exception) {
                LOGGER.warn("Could not release shader variant {}", name, failure)
            }
        }
    }) { plan ->
        plan.link(discard, compile).takeIf { it.isNotEmpty() }
    }.orEmpty()

    /** Only fully validated candidates compete. Never publish or retain an ambiguous group. */
    private fun <T : Any> resolve(
        path: String, graph: ShaderGraph, discard: (T) -> Unit, build: (ShaderPipelinePlan) -> T?,
    ): T? {
        val candidates = recipes[graph.shadingNode?.type]?.filterTo(mutableListOf()) {
            it.id !in disabled && it.shading !in disabled
        } ?: return null
        val compiled = mutableMapOf<Pair<ShaderGlslVersions, Boolean>, ShaderGraphCode>()
        val failures = mutableListOf<String>()
        while (candidates.isNotEmpty()) {
            val tier = candidates.preferred(selections, { it })
            if (tier.isEmpty()) {
                failures += "Cyclic material preference: " + candidates.joinToString { it.id }
                break
            }
            candidates.removeAll(tier)
            var winner: Pair<String, T>? = null
            for (recipe in tier) {
                val result = try {
                    if (recipe.accepts != null && !recipe.accepts(calls(recipe.hosts.getValue(ModelPass.OPAQUE)))) continue
                    val plan = specialize(path, graph, recipe, compiled)
                    for (reason in plan.rejected.values.distinct()) failures += "${recipe.id}: $reason"
                    if (plan.groups.isEmpty()) continue
                    build(plan) ?: continue
                } catch (failure: Exception) {
                    failures += "${recipe.id}: ${failure.message}"
                    continue
                }
                if (winner != null) {
                    discard(winner.second)
                    discard(result)
                    ShaderMaterials.warn(path, "$backend: Ambiguous material adapters: ${winner.first}, ${recipe.id}")
                    return null
                }
                winner = recipe.id to result
            }
            if (winner != null) {
                for (failure in failures) ShaderMaterials.warn(path, "$backend: $failure")
                return winner.second
            }
        }
        ShaderMaterials.warn(path, "$backend: " + failures.joinToString().ifEmpty { "No compatible material adapter" })
        return null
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
