package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.ShaderInstance
import ru.hollowhorizon.hollowengine.LOGGER
import ru.hollowhorizon.hollowengine.bridge.client.ShaderBindingHolder
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.InstancedGeometry
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.terrain.IrisTerrainDepth
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraphsChangedEvent
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderTarget
import ru.hollowhorizon.hollowengine.client.utils.shouldOverrideShaders
import ru.hollowhorizon.hollowengine.fabric.internal.IrisHelper
import java.util.EnumMap
import java.util.IdentityHashMap

class ShaderVariantProgram internal constructor(
    val shader: ShaderInstance,
    val bindings: ShaderBindings,
    internal val material: MaterialWriter? = null,
) {
    internal fun live() = takeIf { shader.id == bindings.program }
}

internal class ModelPrograms(private val base: ShaderVariantProgram, private val batch: ShaderVariantProgram?) {
    val single get() = base.live()
    val instanced get() = batch?.live()
}

/** Render-thread ownership is tied to the renderer or pipeline, including dedicated preview pipelines. */
object ShaderVariants {
    /** Resolve extension-facing names at publication. Draws only look up a graph and its pass. */
    private class Installed(path: String, programs: Map<String, ShaderVariantProgram>) {
        val names = programs.keys
        val passes = EnumMap<ModelPass, ModelPrograms>(ModelPass::class.java)

        init {
            for (pass in ModelPass.entries) {
                val single = programs[pass.variant(path, false)] ?: continue
                passes[pass] = ModelPrograms(single, programs[pass.variant(path, true)])
            }
        }
    }

    private class Pipeline(
        val programs: MutableMap<String, ShaderVariantProgram>,
        val release: (ShaderInstance) -> Unit,
        val materials: MaterialPipeline?,
        val compile: (ShaderVariant) -> ShaderVariantProgram,
    ) {
        val installed = mutableMapOf<String, Installed>()
        val emits: (PbrMaterial) -> Boolean = { material ->
            val pass = installed[material.surface.graph]?.passes?.get(ModelPass.OPAQUE)
            pass?.single?.material?.emits?.invoke(material) == true
        }
        val readsScene: (PbrMaterial) -> Boolean = { material ->
            val pass = installed[material.surface.graph]?.passes?.get(ModelPass.OPAQUE)
            pass?.single?.material?.readsScene?.invoke(material) == true
        }

        fun rebuild(paths: Set<String>?) {
            if (materials == null) return
            val changed = paths ?: (installed.keys + ShaderMaterials.graphs.keys)
            val retired = mutableListOf<ShaderVariantProgram>()
            for (path in changed) {
                if (!ShaderMaterials.isGraph(path, ShaderTarget.SURFACE)) continue
                val graph = ShaderMaterials.read(path)
                val next = try {
                    graph?.let { materials.link(path, it, { program -> release(program.shader) }, compile) }.orEmpty()
                } catch (failure: Exception) {
                    LOGGER.warn("Material {} failed to compile", path, failure)
                    emptyMap()
                }
                installed.remove(path)?.names?.mapNotNullTo(retired, programs::remove)
                if (next.isNotEmpty()) {
                    installed[path] = Installed(path, next)
                    publish(next)
                }
            }
            dispose(retired)
        }

        fun publish(next: Map<String, ShaderVariantProgram>) {
            programs.putAll(next)
            for (program in next.values) program.material?.let { writers[program.shader] = it }
        }

        fun dispose(old: Collection<ShaderVariantProgram>) {
            if (old.isEmpty()) return
            InstancedGeometry.invalidateBindings(old.map { it.shader })
            for (program in old) {
                writers.remove(program.shader)
                try {
                    release(program.shader)
                } catch (failure: Exception) {
                    LOGGER.warn("Could not release shader variant {}", program.shader.name, failure)
                }
            }
        }
    }

    private val writers = IdentityHashMap<ShaderInstance, MaterialWriter>()
    internal fun writer(shader: ShaderInstance) = writers[shader]

    private val pipelines = IdentityHashMap<Any, Pipeline>()
    internal val vanillaEmission get() = pipelines[Minecraft.getInstance().gameRenderer]?.emits
    internal val vanillaSceneReader get() = pipelines[Minecraft.getInstance().gameRenderer]?.readsScene

    init {
        ShaderGraphsChangedEvent.register { event ->
            for (pipeline in pipelines.values) pipeline.rebuild(event.paths)
        }
    }

    internal fun model(material: PbrMaterial, localShadow: Boolean = false): ModelPrograms? {
        if (localShadow) return pipeline(ShaderBackend.VANILLA)?.installed?.get(material.surface.graph)?.passes?.get(ModelPass.SHADOW)
        val shadow = IrisHelper.isShadowRendering()
        val iris = shadow || shouldOverrideShaders()
        val backend = if (iris) ShaderBackend.IRIS else ShaderBackend.VANILLA
        val pass = when {
            shadow -> ModelPass.SHADOW
            iris && material.isTranslucent -> ModelPass.TRANSLUCENT
            else -> ModelPass.OPAQUE
        }
        return pipeline(backend)?.installed?.get(material.surface.graph)?.passes?.get(pass)
    }

    operator fun get(backend: ShaderBackend, name: String) = pipeline(backend)?.programs?.get(name)?.live()

    private fun pipeline(backend: ShaderBackend): Pipeline? {
        val owner = when (backend) {
            ShaderBackend.VANILLA -> Minecraft.getInstance().gameRenderer
            ShaderBackend.IRIS -> if (IrisHelper.hasIris) IrisHelper.currentPipeline() else null
            ShaderBackend.SODIUM -> null
        }
        return pipelines[owner]
    }

    internal fun install(
        owner: Any,
        plan: ShaderPipelinePlan,
        release: (ShaderInstance) -> Unit,
        compile: (ShaderVariant) -> ShaderVariantProgram,
    ) {
        val programs = plan.link({ release(it.shader) }, compile)
        clear(owner)
        val pipeline = Pipeline(programs.toMutableMap(), release, plan.materials, compile)
        pipelines[owner] = pipeline
        pipeline.rebuild(null)
    }

    /** Validate before returning to the group transaction, which only owns successfully returned handles. */
    internal fun link(
        shader: ShaderInstance,
        resources: Set<ShaderResource>,
        release: (ShaderInstance) -> Unit,
        target: () -> ShaderBindingTarget,
    ): ShaderVariantProgram {
        return try {
            requireLinkedProgram(shader.id)
            val host = target()
            val bindings = ShaderBindings.resolve(shader.id, resources, host.samplers, vertexLayout = true)
            host.holder.`hollowengine$setBindings`(bindings.updates(resources))
            ShaderVariantProgram(shader, bindings, resources.filterIsInstance<MaterialBindings>().singleOrNull()?.link(bindings))
        } catch (failure: Exception) {
            try {
                release(shader)
            } catch (cleanup: Exception) {
                failure.addSuppressed(cleanup)
            }
            throw failure
        }
    }

    internal fun clear(owner: Any) {
        if (IrisHelper.hasIris) IrisTerrainDepth.release(owner)
        val pipeline = pipelines.remove(owner) ?: return
        pipeline.dispose(pipeline.programs.values)
    }
}

internal class ShaderBindingTarget(val holder: ShaderBindingHolder, val samplers: HostSamplers)
