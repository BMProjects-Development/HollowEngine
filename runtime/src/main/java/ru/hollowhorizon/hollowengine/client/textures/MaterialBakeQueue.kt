package ru.hollowhorizon.hollowengine.client.textures

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.ModelTexture
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.v2.MeshMaterialBinding
import ru.hollowhorizon.hollowengine.client.scene.ClientModelMount
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.common.textures.availableTexture

/** Collects requests independently of the graphics context. Frame plans let consumers share a sampled binding. */
internal class MaterialBakeQueue {
    private val base = PbrMaterial(alphaCutoff = 0f)
    private val default = MaterialRef.Resource()
    private val bindings = mutableMapOf<Source, MeshMaterialBinding>()
    private val pending = linkedMapOf<Source, Request>()

    val idle get() = pending.isEmpty() && bindings.isEmpty()

    fun clear() {
        pending.clear()
        bindings.clear()
    }

    /** Component identity survives animated parameters. Stateless references can be shared across scenes. */
    data class Source(val component: Component?, val owner: SceneObject?, val ref: MaterialRef?)

    private fun Source.resolve(request: Request): PbrMaterial? {
        val node = request.owner
        if (node.isRemoved || node.scene.isClosed) return null
        val instance = if (request.ref == null) component as? MaterialInstance else null
        if (instance != null && !instance.availableTexture(node.scene)) return null
        val imported = instance?.let { ClientModelMount.ofRoot(node)?.model?.importedMaterials?.get(it.componentId) }
        val clock = component?.ownerOrNull?.let { it.componentSet.entry(component.componentId)?.clipClock }
        val binding = bindings.getOrPut(this, ::MeshMaterialBinding)
        val material = binding.resolve(imported ?: base, instance, request.ref, clock, node)
        val active = material.clipClock?.takeIf { it.seconds != null }
        return if (material.name.isEmpty() && material.clipClock === active) material
        else material.copy(name = "", clipClock = active)
    }

    private class Request(val owner: SceneObject, val ref: MaterialRef?) {
        val demand = BakeDemand()
    }

    class Job(val material: PbrMaterial, val code: ShaderGraphCode) {
        val sources = mutableListOf<Source>()
        val demand = BakeDemand()
        val writes = MaterialWrites(code, material.surface)
        val children = mutableMapOf<TextureSource.Output, Job>()
        val cameras = mutableSetOf<SceneCamera>()
        val inputs = code.sampledImages(material.surface)
        var visiting = false
        var valid = true
        var deferred = false
        var result: BakedMaterial? = null
        var imageSize: Pair<Float, Float>? = null

        /** Direct surface channels cannot add detail beyond their source texels. Unknown sources stay adaptive. */
        fun rasterSize(size: (ResourceLocation) -> RasterSize?): RasterSize? {
            if (inputs.isNotEmpty() || code.linkedOutputs.any { it !in code.directInputs }) return null
            if (code.inputs.any { it !in BASE_INPUTS }) return null
            var extent = SOLID
            fun include(image: ModelTexture): Boolean {
                if (image !is ModelTexture.Resource) return false
                val location = image.location
                if (location == PbrMaterial.MISSING_TEXTURE || location == PbrMaterial.MISSING_NORMAL ||
                    location == PbrMaterial.MISSING_SPECULAR) return true
                val raster = size(location) ?: return false
                extent = if (extent === SOLID) raster else RasterSize(maxOf(extent.width, raster.width),
                    maxOf(extent.height, raster.height), extent.nearest && raster.nearest)
                return true
            }
            if (!include(material.texture)) return null
            for (image in material.maps.values) if (!include(image)) return null
            return extent
        }

        fun prepare() {
            for ((output, child) in children) {
                val channel = BakeChannel.entries.first { it.key == output.output }
                child.demand.request(demand.width, demand.height, channel)
            }
        }

        fun sample(): PbrMaterial? {
            val owner = material.textureOwner
            val timed = material.clipClock?.seconds?.let { material.copy(clipTime = it, clipClock = null) } ?: material
            if (owner == null || inputs.isEmpty()) return timed
            return timed.sampleTextures { output ->
                if (output !in inputs) return@sampleTextures null
                val child = children[output]
                if (child != null) {
                    val channel = BakeChannel.entries.first { it.key == output.output }
                    child.result?.get(channel) ?: return null
                } else SceneTextures.resolve(owner, output, demand.inputWidth, demand.inputHeight) ?: return null
            }
        }

        private val ModelTexture.live get() = animated || this is ModelTexture.Preset

        private companion object {
            val SOLID = RasterSize(1, 1, nearest = true)
            val BASE_INPUTS = baseSurfaceInputs.values.toSet()
        }

        val dynamic get() = ShaderInput.TIME in code.inputs ||
            inputs.any { it !in children || children[it]?.result?.dynamic == true } ||
            material.texture.live || material.maps.values.any { it.live } ||
            code.properties.any { it.type == ShaderType.TEXTURE && it.texture.startsWith('#') }
    }

    fun texture(instance: MaterialInstance, channel: BakeChannel, width: Int, height: Int): Source? {
        val owner = instance.sceneObject ?: return null
        if (!instance.availableTexture(owner.scene)) return null
        return enqueue(Source(instance, null, null), owner, null, width, height, channel)
    }

    fun request(owner: SceneObject, ref: MaterialRef, width: Int, height: Int, consumer: Component?): Source? {
        if (ref is MaterialRef.Instance) {
            val instance = ref.target.resolve<MaterialInstance>(owner) ?: return null
            if (!instance.availableTexture(owner.scene)) return null
            return enqueue(Source(instance, null, null), instance.sceneObject ?: return null, null, width, height, null)
        }
        val value = if (ref == MaterialRef.Default) default else ref
        val source = when {
            consumer != null -> Source(consumer, owner, null)
            value is MaterialRef.Inline && value.material.textures.values.any { it is TextureSource.Output } ->
                Source(null, owner, value)
            else -> Source(null, null, value)
        }
        return enqueue(source, owner, value, width, height, null)
    }

    private fun enqueue(
        source: Source, owner: SceneObject, ref: MaterialRef?, width: Int, height: Int, output: BakeChannel?,
    ): Source? {
        if (width <= 0 || height <= 0) return null
        val request = pending.getOrPut(source) { Request(owner, ref) }
        request.demand.request(width, height, output)
        return source
    }

    /** Children are visited first, then maximum demand flows back from each parent before any draw. */
    fun plan(limit: Int, code: (String) -> ShaderGraphCode?): List<Job> {
        val resolved = mutableMapOf<Source, Job?>()
        val grouped = mutableMapOf<PbrMaterial, Job>()
        val order = mutableListOf<Job>()
        fun visit(source: Source, request: Request): Job? {
            if (source in resolved) return resolved[source]?.takeUnless { it.visiting }
            resolved[source] = null
            val material = source.resolve(request) ?: return null
            val existing = grouped[material]
            if (existing != null) {
                if (existing.visiting) return null
                resolved[source] = existing
                existing.sources.add(source)
                return existing
            }
            val program = code(material.surface.graph) ?: return null
            val job = Job(material, program)
            grouped[material] = job
            resolved[source] = job
            job.sources.add(source)
            job.visiting = true
            for (output in job.inputs) {
                val owner = material.textureOwner ?: continue
                val provider = output.resolve(owner)
                if (provider !is Component || !provider.availableTexture(owner.scene)) {
                    job.valid = false
                    break
                }
                when (provider) {
                    is MaterialInstance -> {
                        val child = visit(Source(provider, null, null), Request(checkNotNull(provider.sceneObject), null))
                        if (child == null || !child.valid) {
                            job.valid = false
                            break
                        }
                        job.children[output] = child
                        if (child.deferred) job.deferred = true
                    }
                    is SceneCamera -> {
                        job.cameras.add(provider)
                        job.deferred = true
                    }
                }
            }
            job.visiting = false
            if (job.valid) order.add(job)
            return job
        }
        for ((source, request) in pending) {
            val job = visit(source, request) ?: continue
            job.demand.include(request.demand, job.writes)
        }
        pending.clear()
        bindings.keys.retainAll(resolved.keys)
        for (job in order.asReversed()) {
            job.demand.limit(limit)
            if (job.demand.channels.isNotEmpty()) job.prepare()
        }
        return order.filter { it.demand.channels.isNotEmpty() }
    }
}

/** Ignore unused sampler overrides, including dormant cycles in branches outside the requested outputs. */
internal fun ShaderGraphCode.sampledImages(spec: MaterialSpec): Set<TextureSource.Output> = buildSet {
    fun image(name: String) {
        (spec.textures[name] as? TextureSource.Output)?.let(::add)
    }
    for (property in properties) if (property.type == ShaderType.TEXTURE) image(property.name)
    for (input in inputs) when (input) {
        ShaderInput.MAIN_TEXTURE, ShaderInput.BASE_COLOR, ShaderInput.BASE_ALPHA -> image(ModelProperties.ALBEDO)
        ShaderInput.BASE_NORMAL -> image(ModelProperties.NORMAL_MAP)
        ShaderInput.BASE_METALLIC, ShaderInput.BASE_ROUGHNESS -> image(ModelProperties.METALLIC_ROUGHNESS_MAP)
        ShaderInput.BASE_EMISSION -> image(ModelProperties.EMISSION_MAP)
        ShaderInput.BASE_OCCLUSION -> image(ModelProperties.OCCLUSION_MAP)
        else -> Unit
    }
}
