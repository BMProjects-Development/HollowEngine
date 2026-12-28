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
    companion object : EventHandler<ShaderPipelineCreateEvent>() {
        override fun post(event: ShaderPipelineCreateEvent): ShaderPipelineCreateEvent = postEach(event) { listener ->
            event.shaders.contribute { shaders ->
                listener(ShaderPipelineCreateEvent(event.backend, event.packName, shaders))
            }
        }
    }
}

class ShaderRecipe internal constructor(
    val source: String,
    internal val patches: List<ShaderPatch> = emptyList(),
    internal val parent: String? = null,
) {
    fun patch(vararg patches: ShaderPatch) = ShaderRecipe(source, this.patches + patches, parent)
}

/** The host keeps its original programs. A recipe can also extend an earlier named variant. */
@ShaderPatchDsl
class PipelineShaders internal constructor(
    val sources: Set<String>,
    private val inherited: Map<String, ShaderRecipe> = emptyMap(),
) {
    private val variants = linkedMapOf<String, ShaderRecipe>()
    internal val materials = linkedMapOf<Pair<String, String>, MaterialRecipe>()

    /** [shading] is the selection key. [accepts] only filters candidates before all passes are validated. */
    fun material(
        shading: String, hosts: Map<ModelPass, String>, instancing: ShaderPatch,
        replaces: Set<ShaderPatch> = emptySet(), id: String = shading,
        accepts: ((Set<String>) -> Boolean)? = null, supersedes: Set<String> = emptySet(), patch: MaterialPatch,
    ) {
        val key = shading to id
        require(shading.isNotBlank() && id.isNotBlank() && key !in materials) { "Duplicate or invalid material: $key" }
        require(ModelPass.OPAQUE in hosts && hosts.values.all { it in sources }) { "Missing host for $shading: $hosts" }
        materials[key] = MaterialRecipe(shading, id, hosts.toMap(), instancing, replaces.toSet(), accepts, supersedes.toSet(), patch)
    }

    internal val groups = mutableListOf<Map<String, ShaderRecipe>>()
    internal val rejected = linkedMapOf<String, String>()

    internal fun contribute(register: (PipelineShaders) -> Unit) {
        val child = PipelineShaders(sources, inherited + variants)
        try {
            register(child)
            require(child.materials.keys.none { it in materials }) { "Duplicate material registration: ${child.materials.keys}" }
            materials.putAll(child.materials)
            variants.putAll(child.variants)
            groups.addAll(child.groups)
            rejected.putAll(child.rejected)
        } catch (failure: Exception) {
            rejected["registration:${rejected.size}"] = failure.toString()
        }
    }

    operator fun contains(name: String) = name in sources || name in variants || name in inherited

    operator fun get(name: String): ShaderRecipe {
        val base = variants[name] ?: inherited[name] ?: return ShaderRecipe(name)
        return ShaderRecipe(base.source, parent = name)
    }

    operator fun set(name: String, recipe: ShaderRecipe) {
        if (name.isBlank() || name in this) {
            rejected["registration:$name"] = "Invalid or duplicate shader name: $name"
            return
        }
        variants[name] = recipe
        groups.add(mapOf(name to recipe))
    }

    /** Publish the whole group only if every recipe matches and all programs link. */
    fun group(declare: PipelineShaders.() -> Unit) {
        val group = PipelineShaders(sources, inherited + variants).apply(declare)
        require(group.materials.isEmpty()) { "Register materials outside a program group" }
        if (group.rejected.isNotEmpty()) {
            rejected.putAll(group.rejected)
            for (name in group.variants.keys) rejected[name] = "Invalid group: ${group.rejected.values.first()}"
            return
        }
        if (group.variants.isEmpty()) return
        variants.putAll(group.variants)
        groups.add(group.variants.toMap())
    }
}

class ShaderVariant internal constructor(
    val name: String,
    val source: String,
    val plan: ShaderPatchPlan,
    internal val parent: String? = null,
)

class ShaderPipelinePlan internal constructor(
    val groups: List<Map<String, ShaderVariant>>,
    val rejected: Map<String, String>,
    internal val materials: MaterialPipeline? = null,
) {
    /** Failed links roll back only the unpublished group. Successful programs belong to the host. */
    internal fun <T : Any> link(discard: (T) -> Unit, compile: (ShaderVariant) -> T): Map<String, T> = buildMap {
        for (group in groups) {
            if (group.values.any { it.parent != null && it.parent !in group && it.parent !in keys }) continue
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
    val rejected = this.rejected.toMutableMap()
    val published = linkedMapOf<String, ShaderVariant>()
    val accepted = groups.mapNotNull { group ->
        try {
            val variants = linkedMapOf<String, ShaderVariant>()
            val batches = group.entries.groupBy { (_, recipe) ->
                Triple(recipe.patches, parents[aliases[recipe.source]], recipe.parent)
            }
            for ((batch, recipes) in batches) {
                val (patches, host, parentName) = batch
                val base = parentName?.let {
                    requireNotNull(variants[it] ?: published[it]) { "Missing parent variant: $it" }
                }
                val parent = base?.plan ?: host
                val programs = recipes.mapTo(linkedSetOf()) { (_, recipe) ->
                    val name = requireNotNull(aliases[recipe.source]) { "Unknown pipeline shader: ${recipe.source}" }
                    require(name in inputs.programs) { "Missing pipeline source: ${recipe.source}" }
                    name
                }
                val keys = inputs.keys.filterTo(linkedSetOf()) { it.program in programs }
                val inherited = base?.plan?.changes.orEmpty().filterKeys { it in keys }
                val subset = ShaderSources.lazy(keys) { key -> inherited[key] ?: inputs[key] }
                val delta = ShaderPatchPlanner(patches).plan(backend, subset, selections, disabled, parent)
                val plan = if (inherited.isEmpty()) delta else delta.withChanges(inherited + delta.changes)
                for (patch in patches) {
                    require(patch in plan.accepted && patch !in parent?.accepted.orEmpty()) {
                        "${patch.id}: ${plan.rejected[patch.id] ?: "disabled or incompatible"}"
                    }
                }
                for ((name, recipe) in recipes) variants[name] = ShaderVariant(name, recipe.source, plan, parentName)
            }
            published.putAll(variants)
            variants
        } catch (failure: Exception) {
            for (name in group.keys) rejected[name] = failure.message ?: failure.javaClass.simpleName
            null
        }
    }
    val pipeline = if (materials.isEmpty()) null else MaterialPipeline(
        backend, inputs, aliases, parents, materials.values.groupBy { it.shading }, selections, disabled,
    )
    return ShaderPipelinePlan(accepted, rejected, pipeline)
}
