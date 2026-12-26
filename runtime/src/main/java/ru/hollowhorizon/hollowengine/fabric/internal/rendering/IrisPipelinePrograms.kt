package ru.hollowhorizon.hollowengine.fabric.internal.rendering

import net.irisshaders.iris.Iris
import net.irisshaders.iris.pipeline.IrisRenderingPipeline
import net.irisshaders.iris.pipeline.programs.ShaderKey
import net.irisshaders.iris.shaderpack.programs.ProgramFallbackResolver
import net.irisshaders.iris.shaderpack.programs.ProgramSet
import net.irisshaders.iris.shaderpack.programs.ProgramSource
import net.minecraft.client.renderer.ShaderInstance
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.*
import ru.hollowhorizon.hollowengine.fabric.internal.IrisHelper
import ru.hollowhorizon.hollowengine.fabric.internal.accessors.IrisRenderingPipelineAccessor
import java.util.Optional

/** Iris owns the linked programs and closes them with the pipeline, including dedicated camera views. */
object IrisPipelinePrograms {
    private var shaderCounter = 0

    operator fun get(name: String): ShaderInstance? {
        val pipeline = IrisHelper.currentPipeline() as? IrisRenderingPipelineAccessor ?: return null
        return pipeline.`hollowengine$variants`()[name]
    }

    internal fun build(
        pipeline: IrisRenderingPipeline,
        set: ProgramSet,
        parent: ShaderPatchPlan?,
    ): Map<String, ShaderInstance> {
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
        return plan.link(host::`hollowengine$discardVariant`) { variant ->
            val key = keys.getValue(variant.source)
            val original = sources.getValue(variant.source)
            val source = patched.getOrPut(original.name to variant.plan) {
                original.withStages(variant.plan.changes)
            }
            LinkedShaderPatches.withPipelineBindings(variant.plan.resources) {
                val name = "hollowengine_variant_${shaderCounter++}"
                if (key.isShadow) host.`hollowengine$createShadowShader`(name, Optional.of(source), key)
                else host.`hollowengine$createShader`(name, Optional.of(source), key)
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
