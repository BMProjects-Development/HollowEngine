package ru.hollowhorizon.hollowengine.client.models.gltf

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import ru.hollowhorizon.hollowengine.common.utils.useRaw
import java.nio.ByteBuffer

@Serializable
data class GltfBufferView(
    val buffer: Int,
    val byteOffset: Int = 0,
    val byteLength: Int,
    val byteStride: Int = 0,
    val target: Int = 0,
    val name: String? = null,
) {
    @Transient
    lateinit var bufferRef: GltfBuffer

    internal fun bytes(): ByteBuffer = bufferRef.data.useRaw { it.slice(byteOffset, byteLength) }
}
