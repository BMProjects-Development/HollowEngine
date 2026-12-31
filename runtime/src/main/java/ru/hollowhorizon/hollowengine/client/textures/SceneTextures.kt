package ru.hollowhorizon.hollowengine.client.textures

import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.Minecraft
import net.minecraft.client.resources.metadata.texture.TextureMetadataSection
import net.minecraft.resources.ResourceLocation
import org.lwjgl.opengl.GL33.GL_VIEWPORT
import org.lwjgl.opengl.GL33.glGetIntegerv
import ru.hollowhorizon.hollowengine.client.models.internal.manager.MaterialSources
import ru.hollowhorizon.hollowengine.client.render.RenderManager
import ru.hollowhorizon.hollowengine.client.shadergraph.ModelProperties
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderType
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.SceneCameraImages
import ru.hollowhorizon.hollowengine.client.ui.panels.SceneUiImages
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.SceneCamera
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.textures.*
import ru.hollowhorizon.hollowengine.common.ui.scene.SurfaceResolution
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSurface
import java.io.DataInputStream

/** Read a live output before binding the consumer's framebuffer and shader. */
internal object SceneTextures : TextureContext {
    private val dimensions = mutableMapOf<ResourceLocation, RasterSize?>()
    private val resolving = mutableSetOf<Pair<TextureProvider, String>>()
    private val viewport = IntArray(4)

    private val pending = linkedMapOf<Component, SurfaceResolution?>()
    private val cameras = ArrayList<SceneCamera>()
    private val published = mutableMapOf<Component, ResourceLocation?>()

    override fun surface(surface: UiSurface): ResourceLocation? {
        if (!RenderManager.isWorldPass) return SceneUiImages.image(surface)
        pending[surface] = null
        return published[surface]
    }

    override fun camera(camera: SceneCamera) = camera(camera, viewportSize())

    private fun camera(camera: SceneCamera, size: SurfaceResolution): ResourceLocation? {
        if (RenderManager.isWorldPass) {
            val previous = pending[camera]
            pending[camera] = if (previous == null) size else SurfaceResolution(
                maxOf(size.width, previous.width), maxOf(size.height, previous.height))
            return published[camera]
        }
        SceneCameraImages.request(camera, size.width, size.height, editor = false, visible = true)
        return SceneCameraImages.image(camera)
    }

    private fun viewportSize(): SurfaceResolution {
        glGetIntegerv(GL_VIEWPORT, viewport)
        if (viewport[2] > 0 && viewport[3] > 0) return SurfaceResolution(viewport[2], viewport[3])
        val window = Minecraft.getInstance().window
        return SurfaceResolution(window.width, window.height)
    }

    /** Prepare last frame's visible consumers outside the pack's shadow and geometry passes. */
    fun beginFrame() {
        published.clear()
        cameras.clear()
        MaterialBaker.beginFrame()
        if (pending.isEmpty()) return
        val requests = pending.toList()
        pending.clear()
        for ((provider, size) in requests) {
            if (!provider.isActive || !provider.availableTexture(provider.scene)) continue
            when (provider) {
                is UiSurface -> published[provider] = SceneUiImages.image(provider)
                is SceneCamera -> {
                    if (size == null) continue
                    SceneCameraImages.request(provider, size.width, size.height, editor = false, visible = true)
                    cameras.add(provider)
                }
            }
        }
    }

    fun publishCameras() {
        for (camera in cameras) published[camera] = SceneCameraImages.image(camera)
        cameras.clear()
        MaterialBaker.publishCameras()
    }

    internal var generation = 0L
        private set

    fun clear() {
        generation++
        MaterialBaker.clear()
        pending.clear()
        published.clear()
        cameras.clear()
    }

    private fun TextureSource.Output.available(owner: SceneObject) =
        resolve(owner)?.takeIf { it is Component && it.availableTexture(owner.scene) }

    override fun material(material: MaterialInstance, output: String): ResourceLocation? {
        val size = viewportSize()
        return material(material, output, size.width, size.height)
    }

    fun material(material: MaterialInstance, output: String, width: Int, height: Int): ResourceLocation? =
        MaterialBaker.texture(material, output, width, height)

    fun material(owner: SceneObject, ref: MaterialRef, consumer: Component? = null): BakedMaterial? {
        val size = viewportSize()
        return material(owner, ref, size.width, size.height, consumer)
    }

    fun material(owner: SceneObject, ref: MaterialRef, width: Int, height: Int, consumer: Component? = null): BakedMaterial? =
        MaterialBaker.request(owner, ref, width, height, consumer)

    fun version(location: ResourceLocation): Long? = MaterialBaker.version(location)

    fun resolve(owner: SceneObject, source: TextureSource): ResourceLocation? = resolve(owner, source, this)

    fun resolve(owner: SceneObject, source: TextureSource, width: Int, height: Int): ResourceLocation? {
        if (source is TextureSource.Asset) return MaterialSources.resolveTexture(source.location)
        if (width <= 0 || height <= 0) return null
        return resolve(owner, source, object : TextureContext by SceneTextures {
            override fun material(material: MaterialInstance, output: String) =
                SceneTextures.material(material, output, width, height)
            override fun camera(camera: SceneCamera) = SceneTextures.camera(camera, SurfaceResolution(width, height))
        })
    }

    private fun resolve(owner: SceneObject, source: TextureSource, context: TextureContext): ResourceLocation? {
        if (source is TextureSource.Asset) return MaterialSources.resolveTexture(source.location)
        require(source is TextureSource.Output)
        val provider = source.available(owner) ?: return null
        val key = provider to source.output
        if (!resolving.add(key)) return null
        return try {
            provider.texture(source.output, context)
        } finally {
            resolving.remove(key)
        }
    }

    fun snapshot(owner: SceneObject, material: MaterialSpec): MaterialSpec {
        var images: MutableMap<String, TextureSource>? = null
        for ((key, output) in material.textures) {
            if (output !is TextureSource.Output) continue
            if (images == null) images = material.textures.toMutableMap()
            val location = resolve(owner, output)
            if (location == null) images.remove(key) else images[key] = TextureSource.Asset(location.toString())
        }
        return if (images == null) material else material.copy(textures = images)
    }

    /** Header reads are shared between the editor and rendering. Never bind a texture for layout. */
    fun size(owner: SceneObject, source: TextureSource): Pair<Int, Int>? = size(owner, source, mutableSetOf())

    fun size(owner: SceneObject, ref: MaterialRef): Pair<Int, Int>? = when (ref) {
        MaterialRef.Default -> null
        is MaterialRef.Resource -> size(owner, MaterialSpec(graph = ref.id), mutableSetOf())
        is MaterialRef.Inline -> size(owner, ref.material, mutableSetOf())
        is MaterialRef.Instance -> size(owner, TextureSource.Output(ref.target, MaterialInstance.COLOR))
    }

    private fun size(owner: SceneObject, spec: MaterialSpec, visited: MutableSet<MaterialInstance>): Pair<Int, Int>? {
        val graph = ShaderMaterials.read(spec.graph)
        fun image(key: String) = spec.textures[key] ?: graph?.property(key)?.texture
            ?.takeIf(String::isNotBlank)?.let(TextureSource::Asset)
        image(ModelProperties.ALBEDO)?.let { size(owner, it, visited) }?.let { return it }
        for (property in graph?.properties.orEmpty()) {
            if (property.type != ShaderType.TEXTURE || property.name == ModelProperties.ALBEDO) continue
            image(property.name)?.let { size(owner, it, visited) }?.let { return it }
        }
        return spec.textures.values.firstNotNullOfOrNull { size(owner, it, visited) }
    }

    private fun size(owner: SceneObject, source: TextureSource, visited: MutableSet<MaterialInstance>): Pair<Int, Int>? {
        if (source is TextureSource.Output) {
            val provider = source.resolve(owner) ?: return null
            if (provider is MaterialInstance) {
                if (!visited.add(provider)) return null
                return size(provider.sceneObject ?: return null, provider.material, visited)
            }
            return provider.textureSize(source.output)
        }
        val name = (source as TextureSource.Asset).location.takeIf { it.isNotBlank() } ?: return null
        val location = ResourceLocation.tryParse(name) ?: return null
        return raster(location)?.size
    }

    fun raster(location: ResourceLocation): RasterSize? = synchronized(dimensions) {
        if (location in dimensions) dimensions[location]
        else pngSize(location).also { dimensions[location] = it }
    }

    fun reload() {
        synchronized(dimensions) { dimensions.clear() }
        if (RenderSystem.isOnRenderThread()) clear() else RenderSystem.recordRenderCall { clear() }
    }

    private fun pngSize(location: ResourceLocation): RasterSize? = runCatching {
        val resource = Minecraft.getInstance().resourceManager.getResource(location).orElse(null) ?: return null
        DataInputStream(resource.open()).use { input ->
            if (input.readLong() != 0x89504E470D0A1A0AuL.toLong()) return null
            input.skipNBytes(8)
            val width = input.readInt()
            val height = input.readInt()
            if (width <= 0 || height <= 0) return null
            val filter = resource.metadata().getSection(TextureMetadataSection.SERIALIZER).orElse(null)
            RasterSize(width, height, filter?.isBlur != true)
        }
    }.getOrNull()
}
