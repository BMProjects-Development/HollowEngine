package ru.hollowhorizon.hollowengine.client.models.gltf

import com.mojang.blaze3d.platform.NativeImage
import com.mojang.blaze3d.systems.RenderSystem
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.ModelImageDecoder
import ru.hollowhorizon.hollowengine.client.utils.mc
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.files.EngineAssets

@Serializable
data class GltfImage(
    var uri: String? = null,
    val mimeType: String? = null,
    val bufferView: Int = -1,
    val name: String? = null
) {
    @Transient
    var bufferViewRef: GltfBufferView? = null

    @Transient
    private var registeredAt: ResourceLocation? = null

    /** Several glTF texture entries can sample the same image. Decode and upload it once per model. */
    internal fun register(id: ResourceLocation) {
        if (registeredAt == id) return
        val image = decode(id)
        fun upload() {
            mc.textureManager.register(id, DynamicTexture(image))
        }
        if (RenderSystem.isOnRenderThreadOrInit()) upload() else RenderSystem.recordRenderCall { upload() }
        registeredAt = id
    }

    internal fun decode(id: ResourceLocation): NativeImage {
        val source = id.toString()
        bufferViewRef?.let { return ModelImageDecoder.decode(it.bytes(), source) }
        val path = requireNotNull(uri) { "Missing glTF image source for $id" }
        val bytes = if (path.startsWith("data:", true)) decodeGltfDataUri(path)
        else EngineAssets.readBytesOrThrow(id, LogicalSide.CLIENT)
        return ModelImageDecoder.decode(bytes, source)
    }
}
