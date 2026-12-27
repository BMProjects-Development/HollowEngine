package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import ru.hollowhorizon.hollowengine.LOGGER
import ru.hollowhorizon.hollowengine.client.render.lighting.patches.*
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr.*
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.PRINCIPLED
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.UNLIT
import ru.hollowhorizon.hollowengine.common.events.ClientEvent
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.factory.EventHandler
import ru.hollowhorizon.hollowengine.fabric.internal.rendering.irisInstancing

/**
 * One transaction per host program set. Use [packName] as a hint only.
 * A handler contributes candidates. All selectors and dependencies are checked after dispatch.
 */
class ShaderProgramCreateEvent internal constructor(
    val backend: ShaderBackend,
    val packName: String?,
    val sources: ShaderSources,
) : ClientEvent {
    companion object : EventHandler<ShaderProgramCreateEvent>() {
        override fun post(event: ShaderProgramCreateEvent): ShaderProgramCreateEvent = postEach(event) { listener ->
            val contribution = ShaderProgramCreateEvent(event.backend, event.packName, event.sources)
            try {
                listener(contribution)
                contribution.candidates.values.forEach(event::patch)
                event.rejected.putAll(contribution.rejected)
            } catch (failure: Exception) {
                event.rejected["registration:${event.rejected.size}"] = failure.toString()
            }
        }
    }

    val programs get() = sources.programs
    internal val candidates = linkedMapOf<String, ShaderPatch>()
    internal val rejected = linkedMapOf<String, String>()

    fun patch(patch: ShaderPatch) {
        if (patch.backend != null && patch.backend != backend) return
        val existing = candidates.putIfAbsent(patch.id, patch)
        if (existing != null && existing !== patch) {
            rejected["registration:${patch.id}"] = "Duplicate shader patch: ${patch.id}"
        }
    }
}

/** Built-in registration is shared by the client, previews, reloads and the offline validator. */
@ClientOnly
object ShaderPatches {
    private fun onProgramCreate(event: ShaderProgramCreateEvent) {
        when (event.backend) {
            ShaderBackend.VANILLA -> event.patch(vanillaLighting)
            ShaderBackend.SODIUM -> event.patch(sodiumLighting)
            ShaderBackend.IRIS -> {
                event.patch(complementaryLighting)
                event.patch(bslLighting)
                event.patch(localLighting)
            }
        }
    }

    private fun onPipelineCreating(event: ShaderPipelineCreateEvent) {
        val shaders = event.shaders
        when (event.backend) {
            ShaderBackend.VANILLA -> if (GLTF_ENTITY in shaders) {
                shaders[INSTANCED_OPAQUE] = shaders[GLTF_ENTITY].patch(vanillaInstancing)
                val hosts = mapOf(ModelPass.OPAQUE to GLTF_ENTITY)
                shaders.material(PRINCIPLED, hosts, vanillaInstancing) { program, code, _ ->
                    vanillaMaterial(program, code, lit = true)
                }
                shaders.material(UNLIT, hosts, vanillaInstancing, replaces = setOf(vanillaLighting)) { program, code, _ ->
                    vanillaMaterial(program, code, lit = false)
                }
            }
            ShaderBackend.IRIS -> if (ModelPass.OPAQUE.program in shaders && ModelPass.TRANSLUCENT.program in shaders) {
                val hosts = ModelPass.entries.filter { it != ModelPass.SHADOW || it.program in shaders }
                    .associateWith { it.program }
                for (adapter in listOf(bslMaterials, complementaryMaterials, complementaryIntegrated)) {
                    for (model in listOf(PRINCIPLED, UNLIT)) {
                        shaders.material(model, hosts, irisInstancing, id = adapter.id, accepts = adapter.accepts) { program, code, pass ->
                            materialModule(program, code)
                            irisMaterial(program, code, pass == ModelPass.SHADOW, adapter)
                        }
                    }
                }
                shaders.group {
                    this[INSTANCED_OPAQUE] = this[ModelPass.OPAQUE.program].patch(irisInstancing)
                    this[INSTANCED_TRANSLUCENT] = this[ModelPass.TRANSLUCENT.program].patch(irisInstancing)
                    if (ModelPass.SHADOW in hosts) this[INSTANCED_SHADOW] = this[ModelPass.SHADOW.program].patch(irisInstancing)
                }
            }
            ShaderBackend.SODIUM -> Unit
        }
    }

    var selections: Map<String, String> = emptyMap()
        set(value) { field = value.toMap() }
    var disabled: Set<String> = emptySet()
        set(value) { field = value.toSet() }

    /** [sources] are the accepted host sources. [aliases] map draw modes to their resolved programs. */
    fun pipeline(
        backend: ShaderBackend,
        sources: ShaderSources,
        packName: String? = null,
        aliases: Map<String, String> = sources.programs.associateWith { it },
        parents: Map<String, ShaderPatchPlan> = emptyMap(),
        selections: Map<String, String> = this.selections,
        disabled: Set<String> = this.disabled,
    ): ShaderPipelinePlan {
        val event = ShaderPipelineCreateEvent(backend, packName, PipelineShaders(aliases.keys))
        try {
            onPipelineCreating(event)
            ShaderPipelineCreateEvent.post(event)
        } catch (failure: Exception) {
            LOGGER.warn("Could not register shader variants for {}", packName ?: backend, failure)
            return ShaderPipelinePlan(emptyList(), mapOf("registration" to failure.toString()))
        }
        val plan = event.shaders.plan(backend, sources, aliases, parents, selections, disabled)
        for ((reason, names) in plan.rejected.keys.groupBy(plan.rejected::getValue)) {
            LOGGER.warn("Rejected shader variants {} for {}: {}", names, packName ?: backend, reason)
        }
        return plan
    }

    fun plan(
        backend: ShaderBackend,
        sources: ShaderSources,
        packName: String? = null,
        selections: Map<String, String> = this.selections,
        disabled: Set<String> = this.disabled,
    ): ShaderPatchPlan {
        val event = ShaderProgramCreateEvent(backend, packName, sources)
        val plan = try {
            onProgramCreate(event)
            ShaderProgramCreateEvent.post(event)
            ShaderPatchPlanner(event.candidates.values).plan(backend, sources, selections, disabled)
                .withRejections(event.rejected)
        } catch (failure: Exception) {
            LOGGER.warn("Could not register shader patches for {}", packName ?: backend, failure)
            return ShaderPatchPlan(emptyMap(), emptyList(), mapOf("registration" to failure.toString()))
        }
        for ((id, reason) in plan.rejected) {
            LOGGER.warn("Rejected shader patch {} for {} ({}): {}", id, packName ?: backend, sources.programs.take(3), reason)
        }
        if (plan.applied.isNotEmpty()) LOGGER.debug("Applied shader patches {} to {} ({})", plan.applied, packName ?: backend, sources.programs.take(3))
        return plan
    }
}
