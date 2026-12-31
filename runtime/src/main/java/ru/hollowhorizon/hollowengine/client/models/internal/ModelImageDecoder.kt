package ru.hollowhorizon.hollowengine.client.models.internal

import com.mojang.blaze3d.platform.NativeImage
import org.lwjgl.stb.STBImage.*
import org.lwjgl.system.MemoryStack
import org.lwjgl.system.MemoryUtil.*
import java.io.IOException
import java.nio.ByteBuffer

internal object ModelImageDecoder {
    fun decode(bytes: ByteArray, source: String): NativeImage {
        val input = memAlloc(bytes.size)
        return try {
            decode(input.put(bytes).flip(), source)
        } finally {
            memFree(input)
        }
    }

    fun decode(input: ByteBuffer, source: String): NativeImage = MemoryStack.stackPush().use { stack ->
        if (!input.hasRemaining()) throw IOException("Empty model texture: $source")
        val width = stack.mallocInt(1)
        val height = stack.mallocInt(1)
        val channels = stack.mallocInt(1)
        val pixels = stbi_load_from_memory(input, width, height, channels, STBI_rgb_alpha)
            ?: throw IOException("Cannot decode model texture $source: ${stbi_failure_reason()}")
        try {
            // NativeImage.close() frees this allocation with stbi_image_free.
            NativeImage(NativeImage.Format.RGBA, width[0], height[0], true, memAddress(pixels))
        } catch (failure: Throwable) {
            stbi_image_free(pixels)
            throw failure
        }
    }
}
