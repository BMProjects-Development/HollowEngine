package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import ru.hollowhorizon.hollowengine.LOGGER
import ru.hollowhorizon.hollowengine.client.render.lighting.patches.*
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.terrain.TERRAIN_SHADOW
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.terrain.terrainShadowPatch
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
            ShaderBackend.IRIS -> if (event.programs.singleOrNull() == TERRAIN_SHADOW) {
                event.patch(terrainShadowPatch)
            } else {
                event.patch(packBloom)
                event.patch(bslVolume)
                event.patch(complementaryVolume)
                event.patch(bslVolumeHistory)
                event.patch(complementaryVolumeHistory)
                event.patch(complementaryLighting)
                event.patch(bslLighting)
                event.patch(localLighting)
                event.patch(packHighlights)
            }
        }
    }

    private fun onPipelineCreating(event: ShaderPipelineCreateEvent) {
        val shaders = event.shaders
        when (event.backend) {
            ShaderBackend.VANILLA -> if (shaders.hasStage(GLTF_ENTITY, ShaderStage.VERTEX)) {
                shaders[INSTANCED_OPAQUE] = shaders[GLTF_ENTITY].patch(vanillaInstancing)
                if (!shaders.hasStage(GLTF_ENTITY, ShaderStage.FRAGMENT)) return
                val unlit = setOf(vanillaLighting)
                shaders[LOCAL_SHADOW] = shaders[GLTF_ENTITY].patch(entityDepth).replacing(unlit)
                val hosts = mapOf(ModelPass.OPAQUE to GLTF_ENTITY, ModelPass.SHADOW to GLTF_ENTITY)
                shaders.material(PRINCIPLED, hosts, vanillaInstancing, replaceForPass = mapOf(ModelPass.SHADOW to unlit)) { program, code, pass ->
                    vanillaMaterial(program, code, lit = pass == ModelPass.OPAQUE, shadow = pass == ModelPass.SHADOW)
                }
                shaders.material(UNLIT, hosts, vanillaInstancing, replaces = unlit) { program, code, pass ->
                    vanillaMaterial(program, code, lit = false, shadow = pass == ModelPass.SHADOW)
                }
            }
            ShaderBackend.IRIS -> if (ModelPass.OPAQUE.program in shaders && ModelPass.TRANSLUCENT.program in shaders) {
                val hosts = ModelPass.entries.filter { it != ModelPass.SHADOW || it.program in shaders }
                    .associateWith { it.program }
                val unlit = setOf(localLighting, packHighlights)
                for (adapter in listOf(bslMaterials, complementaryMaterials, complementaryIntegrated)) {
                    for (model in listOf(PRINCIPLED, UNLIT)) {
                        val replaces = if (model == UNLIT) unlit else emptySet()
                        shaders.material(model, hosts, irisInstancing, replaces = replaces, id = adapter.id, accepts = adapter.accepts) { program, code, pass ->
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
        val event = ShaderPipelineCreateEvent(backend, packName, PipelineShaders(aliases, sources.keys))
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
    ): ShaderPatchPlan = plans(backend, sources, packName, selections, disabled).first()

    /** Each attempt owns its handles until it returns successfully. Registration runs once per host. */
    internal fun <T : Any> activate(
        backend: ShaderBackend, sources: ShaderSources, packName: String? = null, link: (ShaderPatchPlan) -> T,
    ): T? {
        for (plan in plans(backend, sources, packName, selections, disabled)) {
            if (plan.accepted.isEmpty()) continue
            try {
                val result = link(plan)
                LOGGER.debug("Activated shader patches {} on {}", plan.applied, packName ?: backend)
                return result
            } catch (failure: Exception) {
                LOGGER.warn("Could not activate ${plan.applied} on ${packName ?: backend}", failure)
            }
        }
        return null
    }

    private fun plans(
        backend: ShaderBackend, sources: ShaderSources, packName: String?, selections: Map<String, String>, disabled: Set<String>,
    ): Sequence<ShaderPatchPlan> = sequence {
        val event = ShaderProgramCreateEvent(backend, packName, sources)
        try {
            onProgramCreate(event)
            ShaderProgramCreateEvent.post(event)
            val planner = ShaderPatchPlanner(event.candidates.values)
            for (candidate in planner.alternatives(backend, sources, selections, disabled)) {
                val plan = candidate.withRejections(event.rejected)
                for ((id, reason) in plan.rejected) {
                    LOGGER.warn("Rejected shader patch {} for {} ({}): {}", id, packName ?: backend, sources.programs.take(3), reason)
                }
                yield(plan)
            }
        } catch (failure: Exception) {
            LOGGER.warn("Could not register shader patches for {}", packName ?: backend, failure)
            yield(ShaderPatchPlan(emptyMap(), emptyList(), mapOf("registration" to failure.toString())))
        }
    }
}
