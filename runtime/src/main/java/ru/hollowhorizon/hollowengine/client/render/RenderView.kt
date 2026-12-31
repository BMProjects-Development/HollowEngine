package ru.hollowhorizon.hollowengine.client.render

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.vertex.ByteBufferBuilder
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import org.joml.Matrix4fc

/** Typed attribute key attached to a [RenderView] without coupling [RenderView] to any specific subsystem. */
class RenderViewKey<T : Any>(val name: String) {
    override fun toString(): String = "RenderViewKey($name)"
}

/** A view that must draw immediately owns its vertices independently of the level's entity batches. */
internal class ViewBuffers : AutoCloseable {
    private val storage = ByteBufferBuilder(RenderType.SMALL_BUFFER_SIZE)
    val source = MultiBufferSource.immediate(storage)
    override fun close() = storage.close()
}

internal val VIEW_BUFFERS = RenderViewKey<MultiBufferSource.BufferSource>("view_buffers")
internal val RenderView.buffers: MultiBufferSource.BufferSource
    get() = this[VIEW_BUFFERS] ?: Minecraft.getInstance().renderBuffers().bufferSource()

/**
 * View parameters shared across every [RenderPass] executed for a single frame or preview panel.
 */
class RenderView(
    val modelView: Matrix4fc,
    val projection: Matrix4fc,
    val timeSeconds: Float = 0f,
    val isPreview: Boolean = false,
    val isShadow: Boolean = false,
    val viewToLocal: Matrix4fc? = null,
    val target: RenderTarget? = null,
    private val extras: Map<RenderViewKey<*>, Any> = emptyMap(),
) {
    @Suppress("UNCHECKED_CAST")
    operator fun <T : Any> get(key: RenderViewKey<T>): T? = extras[key] as? T

    fun <T : Any> with(key: RenderViewKey<T>, value: T): RenderView = RenderView(
        modelView = modelView,
        projection = projection,
        timeSeconds = timeSeconds,
        isPreview = isPreview,
        isShadow = isShadow,
        viewToLocal = viewToLocal,
        target = target,
        extras = extras + (key to value),
    )
}
