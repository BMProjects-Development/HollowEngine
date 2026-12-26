package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.ShaderInstance
import ru.hollowhorizon.hollowengine.LOGGER
import ru.hollowhorizon.hollowengine.bridge.client.ShaderBindingHolder
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.StaticGeometry
import ru.hollowhorizon.hollowengine.fabric.internal.IrisHelper
import java.util.IdentityHashMap

class ShaderVariantProgram internal constructor(val shader: ShaderInstance, val bindings: ShaderBindings)

/** Render-thread ownership is tied to the renderer or pipeline, including dedicated preview pipelines. */
object ShaderVariants {
    private class Pipeline(
        val programs: Map<String, ShaderVariantProgram>,
        val release: (ShaderInstance) -> Unit,
    )

    private val pipelines = IdentityHashMap<Any, Pipeline>()

    operator fun get(backend: ShaderBackend, name: String): ShaderVariantProgram? {
        val owner = when (backend) {
            ShaderBackend.VANILLA -> Minecraft.getInstance().gameRenderer
            ShaderBackend.IRIS -> if (IrisHelper.hasIris) IrisHelper.currentPipeline() else null
            ShaderBackend.SODIUM -> null
        }
        val variant = pipelines[owner]?.programs?.get(name) ?: return null
        return variant.takeIf { it.shader.id == it.bindings.program }
    }

    internal fun install(
        owner: Any,
        plan: ShaderPipelinePlan,
        release: (ShaderInstance) -> Unit,
        compile: (ShaderVariant) -> ShaderVariantProgram,
    ) {
        val programs = plan.link({ release(it.shader) }, compile)
        clear(owner)
        if (programs.isNotEmpty()) pipelines[owner] = Pipeline(programs, release)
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
            ShaderVariantProgram(shader, bindings)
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
        val pipeline = pipelines.remove(owner) ?: return
        val shaders = pipeline.programs.values.map { it.shader }
        StaticGeometry.invalidateBindings(shaders)
        for (shader in shaders) {
            try {
                pipeline.release(shader)
            } catch (failure: Exception) {
                LOGGER.warn("Could not release shader variant {}", shader.name, failure)
            }
        }
    }
}

internal class ShaderBindingTarget(val holder: ShaderBindingHolder, val samplers: HostSamplers)
