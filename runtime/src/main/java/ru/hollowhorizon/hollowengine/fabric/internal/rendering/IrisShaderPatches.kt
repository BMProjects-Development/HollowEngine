package ru.hollowhorizon.hollowengine.fabric.internal.rendering

import com.mojang.blaze3d.pipeline.RenderTarget as SceneTarget
import net.irisshaders.iris.Iris
import net.irisshaders.iris.gl.framebuffer.ViewportData
import net.irisshaders.iris.gl.program.GlUniform1iCall
import net.irisshaders.iris.gl.texture.InternalTextureFormat
import net.irisshaders.iris.pathways.FullScreenQuadRenderer
import net.irisshaders.iris.pipeline.IrisRenderingPipeline
import net.irisshaders.iris.pipeline.WorldRenderingPipeline
import net.irisshaders.iris.shaderpack.loading.ProgramArrayId
import net.irisshaders.iris.shaderpack.loading.ProgramId
import net.irisshaders.iris.shaderpack.programs.ComputeSource
import net.irisshaders.iris.shaderpack.programs.ProgramSet
import net.irisshaders.iris.shaderpack.programs.ProgramSource
import net.irisshaders.iris.targets.RenderTarget
import org.lwjgl.opengl.GL20.glGetAttribLocation
import org.lwjgl.opengl.GL20.glGetUniformLocation
import ru.hollowhorizon.hollowengine.LOGGER
import ru.hollowhorizon.hollowengine.bridge.client.ShaderSamplers
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.MATERIAL_SAMPLERS
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.client.render.lighting.patches.WORLD_LIGHTING
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.terrain.IrisTerrainDepth
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.*
import ru.hollowhorizon.hollowengine.fabric.internal.IrisHelper
import ru.hollowhorizon.hollowengine.fabric.internal.accessors.IrisRenderingPipelineAccessor
import ru.hollowhorizon.hollowengine.fabric.internal.accessors.IrisShaderBridge
import ru.hollowhorizon.hollowengine.fabric.internal.accessors.ProgramSetAccessor
import java.util.WeakHashMap
import java.util.function.Consumer
import java.util.function.Function

/** Iris constructs all views of a dimension from the same ProgramSet. Keep its original set untouched. */
internal object IrisShaderPatches : IrisShaderBridge {
    private class ActivePlan(set: ProgramSet, val patch: ShaderPatchPlan) {
        val volumeOutput = set.getComposite(ProgramArrayId.Composite).singleOrNull { pass ->
            pass != null && LocalVolumeDepth in patch.resourcesByProgram[pass.name].orEmpty()
        }?.directives?.takeIf { it.viewportScale == ViewportData.defaultValue() }?.drawBuffers?.firstOrNull()
    }

    private val plans = WeakHashMap<ProgramSet, ActivePlan>()
    fun hasWorldLighting(): Boolean = provides(WORLD_LIGHTING)
    fun hasVolumeComposite(): Boolean = provides(VOLUME_COMPOSITE)

    /** Borrow the current view's opaque depth after Iris has captured both depth copies. */
    fun volumeDepth(target: SceneTarget): Int {
        val pipeline = IrisHelper.currentPipeline() as? IrisRenderingPipeline ?: return 0
        if (!pipeline.shouldOverrideShaders() || pipeline.isBeforeTranslucent || IrisHelper.isShadowRendering()) return 0
        val access = pipeline as? IrisRenderingPipelineAccessor ?: return 0
        val index = plans[access.programSet]?.volumeOutput ?: return 0
        val targets = access.`hollowengine$renderTargets`()
        if (target.depthTextureId <= 0 || targets.depthTexture != target.depthTextureId) return 0
        if (targets.currentWidth != target.width || targets.currentHeight != target.height) return 0
        val output = targets.get(index) ?: return 0
        if (output.width != target.width || output.height != target.height) return 0
        // The pre-hand copy stays conservative even when the hand has a different projection.
        val world = targets.depthTextureNoHand.textureId
        return if (world > 0) world else targets.depthTextureNoTranslucents.textureId.coerceAtLeast(0)
    }

    private fun provides(feature: String): Boolean {
        val pipeline = IrisHelper.currentPipeline() as? IrisRenderingPipelineAccessor ?: return false
        return plans[pipeline.programSet]?.patch?.accepted?.any { feature in it.provides } == true
    }
    private var construction: Construction? = null

    private class Construction {
        var rollback: Consumer<Throwable>? = null
        var bindingError: Exception? = null
    }

    override fun onConstructionFailure(rollback: Consumer<Throwable>) {
        construction?.rollback = rollback
    }

    override fun create(
        original: ProgramSet,
        factory: Function<ProgramSet, IrisRenderingPipeline>,
    ): IrisRenderingPipeline {
        val sources = original.sources()
        return ShaderPatches.activate(ShaderBackend.IRIS, sources, Iris.getCurrentPackName()) { plan ->
            val patched = original.patched(sources, plan.changes)
            plans[patched] = ActivePlan(patched, plan)
            try {
                createPipeline(patched, factory)
            } catch (failure: Exception) {
                plans.remove(patched)
                throw failure
            }
        } ?: createPipeline(original, factory)
    }

    override fun createPrograms(pipeline: IrisRenderingPipeline) {
        if (construction?.bindingError != null) return
        try {
            val set = (pipeline as IrisRenderingPipelineAccessor).programSet
            IrisPipelinePrograms.build(pipeline, set, plans[set]?.patch)
            IrisTerrainDepth.install(pipeline, set)
        } catch (failure: Exception) {
            LOGGER.warn("Could not build shader variants for {}", Iris.getCurrentPackName(), failure)
        }
    }

    override fun beforeSceneMipmaps(
        pipeline: WorldRenderingPipeline, program: String, scene: RenderTarget, alternate: Boolean,
    ) {
        if (program != BLOOM_SOURCE || pipeline !is IrisRenderingPipelineAccessor) return
        val plan = plans[pipeline.programSet]?.patch ?: return
        if (packBloom !in plan.accepted || scene.internalFormat != InternalTextureFormat.R11F_G11F_B10F) return
        val color = if (alternate) scene.altTexture else scene.mainTexture
        WorldViews.current.effects.beforeBloom(color, scene.width, scene.height) { draw ->
            val quad = FullScreenQuadRenderer.INSTANCE
            quad.end()
            try {
                draw()
            } finally {
                quad.begin()
            }
        }
    }

    override fun link(program: Int, reserved: Set<Int>, calls: List<GlUniform1iCall>, target: ShaderSamplers.Holder) {
        val assignments = calls.associate { it.location() to it.value() }
        val textures = buildMap {
            if (assignments.isNotEmpty()) for (name in MATERIAL_SAMPLERS) {
                val location = glGetUniformLocation(program, name)
                assignments[location]?.let { put(name, it) }
            }
        }
        target.`hollowengine$setLayout`(ShaderSamplers.Layout(reserved, assignments, textures))
        val resources = LinkedShaderPatches.pipelineBindings ?: run {
            val current = IrisHelper.currentPipeline() as? IrisRenderingPipelineAccessor ?: return
            plans[current.programSet]?.patch?.resourceGroups ?: return
        }
        if (resources.isEmpty()) return
        val host = HostSamplers(reserved, assignments)

        // Iris builds unrelated programs in the same scope. Validate each participating contract in full.
        val required = resources.filter { group ->
            group.any { input ->
                input is ShaderInput && (if (input.attribute) glGetAttribLocation(program, input.name)
                else glGetUniformLocation(program, input.name)) >= 0
            }
        }.flatten().toSet()
        if (required.isEmpty()) return
        val attempt = construction
        if (attempt?.bindingError != null) return
        try {
            val bindings = ShaderBindings.resolve(program, required, host)
            target.`hollowengine$setBindings`(bindings.updates(required))
        } catch (failure: Exception) {
            if (attempt == null) throw failure
            attempt.bindingError = failure
        }
    }

    fun createPipeline(
        set: ProgramSet,
        factory: Function<ProgramSet, IrisRenderingPipeline>,
    ): IrisRenderingPipeline {
        val plan = plans[set]?.patch
        val previous = construction
        val attempt = Construction()
        construction = attempt
        val pipeline = try {
            LinkedShaderPatches.withPipelineBindings(plan?.resourceGroups.orEmpty()) { factory.apply(set) }
        } catch (failure: Exception) {
            attempt.rollback?.accept(failure)
            throw failure
        } finally {
            construction = previous
        }
        try {
            attempt.bindingError?.let { throw it }
            if (plan == null) return pipeline
            for (shader in (pipeline as IrisRenderingPipelineAccessor).`hollowengine$loadedShaders`()) {
                requireLinkedProgram(shader.id)
            }
        } catch (failure: Exception) {
            try {
                pipeline.destroy()
            } catch (cleanup: Exception) {
                failure.addSuppressed(cleanup)
            }
            throw failure
        }
        return pipeline
    }
}

internal fun ProgramSource.stages(): Map<StageKey, String> = buildMap {
    vertexSource.ifPresent { put(StageKey(name, ShaderStage.VERTEX), it) }
    geometrySource.ifPresent { put(StageKey(name, ShaderStage.GEOMETRY), it) }
    tessControlSource.ifPresent { put(StageKey(name, ShaderStage.TESS_CONTROL), it) }
    tessEvalSource.ifPresent { put(StageKey(name, ShaderStage.TESS_EVALUATION), it) }
    fragmentSource.ifPresent { put(StageKey(name, ShaderStage.FRAGMENT), it) }
}

internal fun ProgramSource.withStages(changes: Map<StageKey, String>, materialCoverage: Boolean = false): ProgramSource {
    val source = stages() + changes
    fun stage(type: ShaderStage) = source[StageKey(name, type)]
    val accessor = parent as ProgramSetAccessor
    val properties = accessor.`hollowengine$properties`()
    return ProgramSource(
        name, stage(ShaderStage.VERTEX), stage(ShaderStage.GEOMETRY), stage(ShaderStage.TESS_CONTROL),
        stage(ShaderStage.TESS_EVALUATION), stage(ShaderStage.FRAGMENT), parent, properties, null,
    ).withDirectiveOverride(if (materialCoverage) accessor.`hollowengine$materialDirectives`(directives) else directives)
}

private fun ProgramSet.sources(): ShaderSources {
    val slots = buildSet {
        for (id in ProgramArrayId.entries) {
            for (i in 0 until id.numPrograms) {
                add(if (i == 0) id.sourcePrefix else "${id.sourcePrefix}$i")
            }
        }
    }
    return ShaderSources(allStages(), slots)
}

private fun ProgramSet.allStages(): Map<StageKey, String> = buildMap {
    fun compute(array: Array<ComputeSource?>) {
        for (shader in array) if (shader != null) {
            shader.source.ifPresent { put(StageKey(shader.name, ShaderStage.COMPUTE), it) }
        }
    }
    for (id in ProgramId.entries) this@allStages.get(id).ifPresent { putAll(it.stages()) }
    for (id in ProgramArrayId.entries) {
        getComposite(id).filterNotNull().forEach { putAll(it.stages()) }
        getCompute(id).filterNotNull().forEach(::compute)
    }
    compute(setup)
    compute(shadowCompute)
    compute(finalCompute)
}

private fun ProgramSet.patched(input: ShaderSources, changes: Map<StageKey, String>): ProgramSet {
    val changed = changes.keys.mapTo(hashSetOf(), StageKey::program)
    val files = changes.filterKeys { it.stage == ShaderStage.COMPUTE || it.program !in input.programs }.mapKeys {
        val extension = when (it.key.stage) {
            ShaderStage.COMPUTE -> "csh"
            ShaderStage.VERTEX -> "vsh"
            ShaderStage.FRAGMENT -> "fsh"
            else -> error("Unsupported new pass stage: ${it.key}")
        }
        "${it.key.program}.$extension"
    }
    val copy = (this as ProgramSetAccessor).`hollowengine$copy`(files)
    val programs = (copy as ProgramSetAccessor).`hollowengine$programs`()
    programs.replaceAll { _, source ->
        if (source != null && source.name in changed) source.withStages(changes) else source
    }
    for (id in ProgramArrayId.entries) {
        val passes = copy.getComposite(id)
        for (index in passes.indices) {
            val pass = passes[index] ?: continue
            if (pass.name in changed) passes[index] = pass.withStages(changes)
        }
    }
    val assembled = copy.allStages()
    require(changes.all { (key, source) -> assembled[key] == source }) {
        "Iris did not accept all program stages: ${changes.keys.filter { assembled[it] != changes[it] }}"
    }
    return copy
}
