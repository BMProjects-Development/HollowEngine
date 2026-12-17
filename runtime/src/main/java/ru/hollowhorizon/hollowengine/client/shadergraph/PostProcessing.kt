package ru.hollowhorizon.hollowengine.client.shadergraph

import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.Tesselator
import com.mojang.blaze3d.vertex.VertexBuffer
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.ShaderInstance
import org.joml.Matrix4f

/** The node bounds in the source image, normalized from the top left. */
internal data class PostRegion(
    val width: Float,
    val height: Float,
    val x: Float = 0f,
    val y: Float = 0f,
    val extentX: Float = 1f,
    val extentY: Float = 1f,
) {
    companion object {
        fun padded(width: Float, height: Float, padding: Float): PostRegion {
            val w = (width + 2f * padding).coerceAtLeast(0.0001f)
            val h = (height + 2f * padding).coerceAtLeast(0.0001f)
            return PostRegion(width, height, padding / w, padding / h, width / w, height / h)
        }
    }
}

internal fun ShaderInstance.bindSource(
    texture: Int, pixelsX: Int, pixelsY: Int, region: PostRegion,
    opaque: Boolean, premultiplied: Boolean, toScreen: Matrix4f,
) {
    setSampler("Source", texture)
    safeGetUniform("SourceSize").set(pixelsX * region.extentX, pixelsY * region.extentY)
    safeGetUniform("LogicalSize").set(region.width, region.height)
    safeGetUniform("SourceRect").set(region.x, region.y, region.extentX, region.extentY)
    safeGetUniform("SourceOpaque").set(if (opaque) 1f else 0f)
    safeGetUniform("Premultiplied").set(if (premultiplied) 1f else 0f)
    safeGetUniform("SourceToScreen").set(toScreen)
    safeGetUniform("PlayerHealth").set(Minecraft.getInstance().player?.health ?: 0f)
}

/** The caller supplies all scene and material uniforms before applying the shader. */
internal fun drawScreenQuad(shader: ShaderInstance, prepare: (ShaderInstance) -> Unit) {
    val format = DefaultVertexFormat.POSITION_TEX
    val builder = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, format)
    builder.addVertex(-1f, -1f, 0f).setUv(0f, 0f)
    builder.addVertex(1f, -1f, 0f).setUv(1f, 0f)
    builder.addVertex(1f, 1f, 0f).setUv(1f, 1f)
    builder.addVertex(-1f, 1f, 0f).setUv(0f, 1f)
    val mesh = builder.build() ?: return
    val buffer = format.immediateDrawVertexBuffer
    buffer.bind()
    try {
        buffer.upload(mesh)
        prepare(shader)
        shader.apply()
        buffer.draw()
    } finally {
        shader.clear()
        VertexBuffer.unbind()
    }
}
