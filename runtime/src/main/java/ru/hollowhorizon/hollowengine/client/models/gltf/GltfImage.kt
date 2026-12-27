package ru.hollowhorizon.hollowengine.client.models.gltf

import com.mojang.blaze3d.platform.NativeImage
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.ModelImageDecoder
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

    internal fun decode(id: ResourceLocation): NativeImage {
        val source = id.toString()
        bufferViewRef?.let { return ModelImageDecoder.decode(it.bytes(), source) }
        val path = requireNotNull(uri) { "Missing glTF image source for $id" }
        val bytes = if (path.startsWith("data:", true)) decodeGltfDataUri(path)
        else EngineAssets.readBytesOrThrow(id, LogicalSide.CLIENT)
        return ModelImageDecoder.decode(bytes, source)
    }
}
