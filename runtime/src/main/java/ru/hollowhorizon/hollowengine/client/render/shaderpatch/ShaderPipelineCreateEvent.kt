package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import ru.hollowhorizon.hollowengine.LOGGER
import ru.hollowhorizon.hollowengine.common.events.ClientEvent
import ru.hollowhorizon.hollowengine.common.events.factory.EventHandler

/** Declares additional programs after the host has accepted its base patches. */
class ShaderPipelineCreateEvent internal constructor(
    val backend: ShaderBackend,
    val packName: String?,
    val shaders: PipelineShaders,
) : ClientEvent {
    companion object : EventHandler<ShaderPipelineCreateEvent>()
}

class ShaderRecipe internal constructor(
    val source: String,
    internal val patches: List<ShaderPatch> = emptyList(),
) {
    fun patch(vararg patches: ShaderPatch) = ShaderRecipe(source, this.patches + patches)
}

/** The host keeps its original programs. A recipe can also extend an earlier named variant. */
@ShaderPatchDsl
class PipelineShaders internal constructor(
    val sources: Set<String>,
    private val inherited: Map<String, ShaderRecipe> = emptyMap(),
) {
    private val variants = linkedMapOf<String, ShaderRecipe>()
    internal val groups = mutableListOf<Map<String, ShaderRecipe>>()

    operator fun contains(name: String) = name in sources || name in variants || name in inherited

    operator fun get(name: String): ShaderRecipe = variants[name] ?: inherited[name] ?: ShaderRecipe(name)

    operator fun set(name: String, recipe: ShaderRecipe) {
        require(name.isNotBlank() && name !in this) { "Invalid or duplicate shader name: $name" }
        variants[name] = recipe
        groups.add(mapOf(name to recipe))
    }

    /** Publish the whole group only if every recipe matches and all programs link. */
    fun group(declare: PipelineShaders.() -> Unit) {
        val group = PipelineShaders(sources, inherited + variants).apply(declare)
        if (group.variants.isEmpty()) return
        variants.putAll(group.variants)
        groups.add(group.variants.toMap())
    }
}

class ShaderVariant internal constructor(val name: String, val source: String, val plan: ShaderPatchPlan)

class ShaderPipelinePlan internal constructor(
    val groups: List<Map<String, ShaderVariant>>,
    val rejected: Map<String, String>,
) {
    /** Failed links roll back only the unpublished group. Successful programs belong to the host. */
    internal fun <T : Any> link(discard: (T) -> Unit, compile: (ShaderVariant) -> T): Map<String, T> = buildMap {
        for (group in groups) {
            val linked = linkedMapOf<String, T>()
            try {
                for ((name, variant) in group) linked[name] = compile(variant)
                putAll(linked)
            } catch (failure: Exception) {
                for (program in linked.values) {
                    try {
                        discard(program)
                    } catch (cleanup: Exception) {
                        failure.addSuppressed(cleanup)
                    }
                }
                LOGGER.warn("Could not link shader variants {}", group.keys, failure)
            }
        }
    }
}

internal fun PipelineShaders.plan(
    backend: ShaderBackend,
    inputs: ShaderSources,
    aliases: Map<String, String>,
    parents: Map<String, ShaderPatchPlan>,
    selections: Map<String, String>,
    disabled: Set<String>,
): ShaderPipelinePlan {
    val rejected = linkedMapOf<String, String>()
    val accepted = groups.mapNotNull { group ->
        try {
            val variants = linkedMapOf<String, ShaderVariant>()
            val batches = group.entries.groupBy { (_, recipe) ->
                recipe.patches to parents[aliases[recipe.source]]
            }
            for ((batch, recipes) in batches) {
                val (patches, parent) = batch
                val programs = recipes.mapTo(linkedSetOf()) { (_, recipe) ->
                    val name = requireNotNull(aliases[recipe.source]) { "Unknown pipeline shader: ${recipe.source}" }
                    require(name in inputs.programs) { "Missing pipeline source: ${recipe.source}" }
                    name
                }
                val keys = inputs.keys.filterTo(linkedSetOf()) { it.program in programs }
                val subset = ShaderSources.lazy(keys, inputs::get)
                val plan = ShaderPatchPlanner(patches).plan(backend, subset, selections, disabled, parent)
                for (patch in patches) {
                    require(patch in plan.accepted && patch !in parent?.accepted.orEmpty()) {
                        "${patch.id}: ${plan.rejected[patch.id] ?: "disabled or incompatible"}"
                    }
                }
                for ((name, recipe) in recipes) variants[name] = ShaderVariant(name, recipe.source, plan)
            }
            variants
        } catch (failure: Exception) {
            for (name in group.keys) rejected[name] = failure.message ?: failure.javaClass.simpleName
            null
        }
    }
    return ShaderPipelinePlan(accepted, rejected)
}
