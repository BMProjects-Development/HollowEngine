package ru.hollowhorizon.hollowengine.client.textures

import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.resources.ResourceLocation
import org.lwjgl.opengl.GL33.glDeleteVertexArrays
import org.lwjgl.opengl.GL33.glGenVertexArrays
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr.MaterialBakeProgram
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr.MaterialBakeShader
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.textures.MaterialBakeQueue.Job
import ru.hollowhorizon.hollowengine.client.textures.MaterialBakeQueue.Source
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.SceneCameraImages
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.textures.TextureSource

/** Render-thread snapshot of all views combined. Bytes include mipmaps and exclude per-view atlases. */
data class MaterialBakeStatistics(
    val materials: Int, val rendered: Int, val textures: Int, val bytes: Long,
) {
    companion object {
        val current get() = MaterialBaker.statistics()
    }
}

/** Producers are gathered during drawing. Only the render thread prepares and publishes last frame's requests. */
internal object MaterialBaker {
    private val queue = MaterialBakeQueue()
    private val programs = mutableMapOf<String, MaterialBakeProgram?>()
    private val waiting = mutableListOf<Job>()
    private val published = mutableMapOf<Source, BakedMaterial>()
    private val images = mutableMapOf<ResourceLocation, Job>()
    private val cache = mutableMapOf<PbrMaterial, Cached>()
    private var revision = 0L
    private var frameStart = 0L
    private var vao = 0

    fun statistics() = MaterialBakeStatistics(
        cache.size, (revision - frameStart).toInt(), images.size,
        cache.values.sumOf { if (it.target.locations.isEmpty()) 0L else it.target.allocation.bytes },
    )

    init {
        ShaderGraphsChangedEvent.register { event ->
            val paths = event.paths
            if (paths == null) clear() else {
                for (path in paths) programs.remove(path)?.close()
                for ((material, cached) in cache) {
                    if (material.surface.graph in paths) cached.result = null
                }
            }
        }
    }

    private class Cached(val target: MaterialBakeTarget) {
        var result: BakedMaterial? = null
        private val dependencies = mutableMapOf<TextureSource.Output, Long>()

        fun current(job: Job): Boolean = result?.dynamic == false &&
            job.children.all { (key, child) -> child.result?.revision?.let { dependencies[key] == it } == true }

        fun publish(job: Job, dynamic: Boolean) {
            dependencies.clear()
            for ((key, child) in job.children) dependencies[key] = checkNotNull(child.result).revision
            result = BakedMaterial(target.locations.toMap(), job.writes, dynamic, ++revision, target.allocation)
        }
    }

    fun version(location: ResourceLocation): Long? = images[location]?.result?.revision

    fun imageSize(location: ResourceLocation): Pair<Float, Float>? {
        val job = images[location] ?: return null
        job.imageSize?.let { return it }
        val owner = job.sources.firstNotNullOfOrNull { (it.component as? MaterialInstance)?.sceneObject }
        val size = owner?.let { SceneTextures.size(it, MaterialRef.Inline(job.material.surface)) }
        val width = size?.first ?: job.demand.width
        val height = size?.second ?: job.demand.height
        return (width.toFloat() to height.toFloat()).also { job.imageSize = it }
    }

    fun texture(instance: MaterialInstance, output: String, width: Int, height: Int): ResourceLocation? {
        val channel = BakeChannel.entries.firstOrNull { it.key == output } ?: return null
        val source = queue.texture(instance, channel, width, height) ?: return null
        return published[source]?.get(channel)
    }

    fun request(owner: SceneObject, ref: MaterialRef, width: Int, height: Int, consumer: Component?): BakedMaterial? {
        val source = queue.request(owner, ref, width, height, consumer) ?: return null
        return published[source]
    }

    fun beginFrame() {
        frameStart = revision
        waiting.clear()
        if (queue.idle && cache.isEmpty()) return
        val limit = RenderSystem.maxSupportedTextureSize()
        val jobs = queue.plan(limit) { path -> program(path)?.code }
        for (job in jobs) job.demand.raster = job.rasterSize(SceneTextures::raster)
        BakeAllocation.plan(jobs.map { it.demand }, limit) { index ->
            val job = jobs[index]
            cache[job.material]?.target?.allocation ?: job.sources.firstNotNullOfOrNull { published[it]?.allocation }
        }
        published.clear()
        images.clear()
        recycle(jobs)
        for (job in jobs) {
            if (job.deferred) {
                for (camera in job.cameras) SceneCameraImages.request(
                    camera, job.demand.inputWidth, job.demand.inputHeight, editor = false, visible = true,
                )
                waiting.add(job)
            } else bake(job)
        }
    }

    /** Reuse compatible targets and retire the others before allocating any new storage. */
    private fun recycle(jobs: List<Job>) {
        val active = jobs.associate { it.material to it.demand.allocation }
        val unused = mutableMapOf<BakeAllocation, ArrayDeque<MaterialBakeTarget>>()
        cache.entries.removeIf { (material, cached) ->
            val size = cached.target.allocation
            if (active[material] == size) return@removeIf false
            unused.getOrPut(size) { ArrayDeque() }.addLast(cached.target)
            true
        }
        for (job in jobs) {
            if (job.material in cache) continue
            val target = unused[job.demand.allocation]?.removeLastOrNull() ?: continue
            cache[job.material] = Cached(target)
        }
        for (targets in unused.values) targets.forEach(MaterialBakeTarget::close)
    }

    fun publishCameras() {
        waiting.forEach(::bake)
        waiting.clear()
    }

    private fun program(path: String): MaterialBakeProgram? {
        if (path in programs) return programs[path]
        val result = try {
            ShaderMaterials.read(path)?.takeIf { it.hasSurface }?.let { MaterialBakeShader(it).link() }
        } catch (failure: Exception) {
            ShaderMaterials.warn(path, failure.message ?: "Failed to compile material bake program")
            null
        }
        programs[path] = result
        return result
    }

    private fun bake(job: Job) {
        try {
            val dynamic = job.dynamic
            val cached = cache.getOrPut(job.material) { Cached(MaterialBakeTarget(job.demand.allocation)) }
            if (dynamic || !cached.current(job)) {
                val shader = program(job.material.surface.graph) ?: return
                val material = job.sample() ?: return
                if (vao == 0) vao = glGenVertexArrays()
                materialBakePass(vao) {
                    cached.target.draw { shader.draw(material) }
                }
                cached.publish(job, dynamic)
            }
            val image = checkNotNull(cached.result)
            job.result = image
            for (source in job.sources) published[source] = image
            for (location in cached.target.locations.values) images[location] = job
        } catch (failure: Exception) {
            cache.remove(job.material)?.target?.close()
            ShaderMaterials.warn(job.material.surface.graph, failure.message ?: "Failed to bake material")
        }
    }

    fun clear() {
        frameStart = revision
        queue.clear()
        waiting.clear()
        published.clear()
        images.clear()
        cache.values.forEach { it.target.close() }
        cache.clear()
        programs.values.forEach { it?.close() }
        programs.clear()
        if (vao != 0) glDeleteVertexArrays(vao)
        vao = 0
    }
}
