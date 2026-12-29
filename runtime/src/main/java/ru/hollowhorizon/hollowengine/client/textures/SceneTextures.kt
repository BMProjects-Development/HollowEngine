package ru.hollowhorizon.hollowengine.client.textures

import net.minecraft.client.Minecraft
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.manager.MaterialSources
import ru.hollowhorizon.hollowengine.client.render.RenderManager
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.SceneCameraImages
import ru.hollowhorizon.hollowengine.client.ui.panels.SceneUiImages
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.SceneCamera
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.textures.*
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSurface
import java.io.DataInputStream

/** Read a live output before binding the consumer's framebuffer and shader. */
internal object SceneTextures : TextureContext {
    private val dimensions = mutableMapOf<ResourceLocation, Pair<Int, Int>?>()
    private val resolving = mutableSetOf<Pair<TextureProvider, String>>()

    private val pending = linkedSetOf<Component>()
    private val cameras = ArrayList<SceneCamera>()
    private val published = mutableMapOf<Component, ResourceLocation?>()

    override fun surface(surface: UiSurface): ResourceLocation? {
        if (!RenderManager.isWorldPass) return SceneUiImages.image(surface)
        pending.add(surface)
        return published[surface]
    }

    override fun camera(camera: SceneCamera): ResourceLocation? {
        if (RenderManager.isWorldPass) {
            pending.add(camera)
            return published[camera]
        }
        requestCamera(camera)
        return SceneCameraImages.image(camera)
    }

    private fun requestCamera(camera: SceneCamera) {
        val window = Minecraft.getInstance().window
        SceneCameraImages.request(camera, window.width, window.height, editor = false, visible = true)
    }

    /** Prepare last frame's visible consumers outside the pack's shadow and geometry passes. */
    fun beginFrame() {
        published.clear()
        cameras.clear()
        if (pending.isEmpty()) return
        val requests = pending.toList()
        pending.clear()
        for (provider in requests) {
            if (!provider.isActive || !provider.availableTexture(provider.scene)) continue
            when (provider) {
                is UiSurface -> published[provider] = SceneUiImages.image(provider)
                is SceneCamera -> {
                    requestCamera(provider)
                    cameras.add(provider)
                }
            }
        }
    }

    fun publishCameras() {
        for (camera in cameras) published[camera] = SceneCameraImages.image(camera)
        cameras.clear()
    }

    fun clear() {
        pending.clear()
        published.clear()
        cameras.clear()
    }

    private fun TextureSource.Output.available(owner: SceneObject) =
        resolve(owner)?.takeIf { it is Component && it.availableTexture(owner.scene) }

    fun resolve(owner: SceneObject, source: TextureSource): ResourceLocation? {
        if (source is TextureSource.Asset) return MaterialSources.resolveTexture(source.location)
        require(source is TextureSource.Output)
        val provider = source.available(owner) ?: return null
        val key = provider to source.output
        if (!resolving.add(key)) return null
        return try {
            provider.texture(source.output, this)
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
    fun size(owner: SceneObject, source: TextureSource): Pair<Int, Int>? {
        if (source is TextureSource.Output) {
            val provider = source.resolve(owner) ?: return null
            return provider.textureSize(source.output)
        }
        val name = (source as TextureSource.Asset).location.takeIf { it.isNotBlank() } ?: return null
        val location = ResourceLocation.tryParse(name) ?: return null
        synchronized(dimensions) {
            if (location in dimensions) return dimensions[location]
            return pngSize(location).also { dimensions[location] = it }
        }
    }

    fun reload() = synchronized(dimensions) { dimensions.clear() }

    private fun pngSize(location: ResourceLocation): Pair<Int, Int>? = runCatching {
        DataInputStream(Minecraft.getInstance().resourceManager.open(location)).use { input ->
            if (input.readLong() != 0x89504E470D0A1A0AuL.toLong()) return null
            input.skipNBytes(8)
            val width = input.readInt()
            val height = input.readInt()
            if (width > 0 && height > 0) width to height else null
        }
    }.getOrNull()
}
