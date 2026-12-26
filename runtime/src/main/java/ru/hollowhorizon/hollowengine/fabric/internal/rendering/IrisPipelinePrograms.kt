package ru.hollowhorizon.hollowengine.fabric.internal.rendering

import net.irisshaders.iris.Iris
import net.irisshaders.iris.pipeline.IrisRenderingPipeline
import net.irisshaders.iris.pipeline.programs.ShaderKey
import net.irisshaders.iris.shaderpack.programs.ProgramFallbackResolver
import net.irisshaders.iris.shaderpack.programs.ProgramSet
import net.irisshaders.iris.shaderpack.programs.ProgramSource
import ru.hollowhorizon.hollowengine.bridge.client.ShaderSamplers
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.*
import ru.hollowhorizon.hollowengine.fabric.internal.accessors.IrisRenderingPipelineAccessor
import java.util.Optional

/** Sampler layouts are finalized inside the constructor, before it returns the linked shader. */
internal object IrisPipelinePrograms {
    private var shaderCounter = 0

    fun build(
        pipeline: IrisRenderingPipeline,
        set: ProgramSet,
        parent: ShaderPatchPlan?,
    ) {
        val host = pipeline as IrisRenderingPipelineAccessor
        val resolver = ProgramFallbackResolver(set)
        val keys = drawModes(pipeline.hasShadowRenderTargets())
        val sources = buildMap {
            for ((name, key) in keys) resolver.resolve(key.program).ifPresent { put(name, it) }
        }
        val programs = sources.values.distinctBy(ProgramSource::getName)
        val stages = ShaderSources(buildMap { programs.forEach { putAll(it.stages()) } })
        val plan = ShaderPatches.pipeline(
            ShaderBackend.IRIS, stages, Iris.getCurrentPackName(), sources.mapValues { it.value.name },
            parents = if (parent == null) emptyMap() else stages.programs.associateWith { parent },
        )
        val patched = mutableMapOf<Pair<String, ShaderPatchPlan>, ProgramSource>()
        val discard = host::`hollowengine$discardVariant`
        ShaderVariants.install(pipeline, plan, discard) { variant ->
            val key = keys.getValue(variant.source)
            val original = sources.getValue(variant.source)
            val source = patched.getOrPut(original.name to variant.plan) {
                original.withStages(variant.plan.changes)
            }
            val shader = LinkedShaderPatches.withPipelineBindings(emptyList()) {
                val name = "hollowengine_variant_${shaderCounter++}"
                if (key.isShadow) host.`hollowengine$createShadowShader`(name, Optional.of(source), key)
                else host.`hollowengine$createShader`(name, Optional.of(source), key)
            }
            val required = variant.plan.resourcesByProgram[original.name].orEmpty()
            ShaderVariants.link(shader, required, discard) {
                val holder = (shader as ShaderSamplers).`hollowengine$samplers`()
                val layout = holder.`hollowengine$layout`()
                ShaderBindingTarget(holder, HostSamplers(layout.reserved, layout.assignments))
            }
        }
    }

    private fun drawModes(shadows: Boolean): Map<String, ShaderKey> = buildMap {
        val keys = ShaderKey.entries.filter { shadows || !it.isShadow }
        for (key in keys) put("iris:${key.name.lowercase()}", key)
        for ((name, modes) in keys.groupBy { it.program.sourceName }) {
            modes.singleOrNull()?.let { put(name, it) }
        }
        for (key in listOf(ShaderKey.ENTITIES_CUTOUT, ShaderKey.ENTITIES_TRANSLUCENT, ShaderKey.SHADOW_ENTITIES_CUTOUT)) {
            if (key in keys) put(key.program.sourceName, key)
        }
    }
}
