package ru.hollowhorizon.hollowengine.client.ui.render

import com.mojang.blaze3d.systems.RenderSystem
import org.joml.Matrix4f
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL30
import ru.hollowhorizon.hollowengine.client.shadergraph.PostRegion
import ru.hollowhorizon.hollowengine.client.ui.DrawBackdropFilterCommand
import ru.hollowhorizon.hollowengine.client.ui.UiMatrix4
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.layout.transformedLocalRect
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterEffect
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

internal fun drawBackdrop(
    pool: UiFramebufferPool, post: UiPostProcessor, command: DrawBackdropFilterCommand,
    transform: UiMatrix4, screenTransform: UiMatrix4, target: RenderTargetState, transparent: Boolean, restore: () -> Unit,
) {
    val rect = command.rect.copy(x = 0f, y = 0f)
    val sx = target.width / target.logicalWidth
    val sy = target.height / target.logicalHeight
    val pixelScale = target.scale * transformResolutionScale(transform)
    val pad = command.filter.effects.sumOf {
        if (it is UiFilterEffect.Blur && it.requiresLayer) gaussianSamplePadding(it.radius * pixelScale) else 0
    }
    val local = transformedLocalRect(rect, transform)
    val bounds = backdropSampleBounds(local, target.width, target.height, sx, sy, pad)
    if (bounds == null || rect.width <= 0f || rect.height <= 0f) {
        restore()
        return
    }

    val remap = !transform.isAxisAligned || transform.transformX(0f) > transform.transformX(rect.width) ||
        transform.transformY(0f) > transform.transformY(rect.height)
    val w = bounds.width
    val h = bounds.height
    var region = PostRegion(rect.width, rect.height, (local.x * sx - bounds.x) / bounds.width,
        (local.y * sy - bounds.y) / bounds.height, local.width * sx / bounds.width, local.height * sy / bounds.height)
    var original: UiFramebuffer? = null
    var owned: UiFramebuffer? = null
    try {
        val output = try {
            val capture = pool.acquire(w, h).also { owned = it }
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, target.framebufferId)
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, capture.framebuffer)
            val top = target.y + target.height - bounds.y
            GL30.glBlitFramebuffer(
                target.x + bounds.x, top - bounds.height, target.x + bounds.x + bounds.width, top,
                0, 0, w, h, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST,
            )
            if (transparent && target.framebuffer == null) post.panel?.takeIf { it.projectsWorld }?.let { view ->
                capture.bind()
                uiWriteAlpha(true)
                configureLayerProjection(w.toFloat(), h.toFloat())
                val projection = Matrix4f(view.toScreen)
                    .translate(bounds.x / sx, bounds.y / sy, 0f).scale(w / sx, h / sy, 1f)
                UiTextureEffects.projectWorld(view.color, view.depth, w.toFloat(), h.toFloat(), projection)
            }
            val input = if (remap) {
                val scale = min(pixelScale,
                    (RenderSystem.maxSupportedTextureSize() - 2 * pad).coerceAtLeast(1) / max(rect.width, rect.height))
                val padding = pad / scale
                region = PostRegion.padded(rect.width, rect.height, padding)
                mapBackdrop(pool, capture, rect, padding, scale, transform, bounds, sx, sy, !transparent)
                    .also { pool.release(capture) }
            } else capture
            owned = input
            if (transparent && (command.opacity < 1f || command.radius > 0f)) {
                val copy = pool.acquire(input.width, input.height, input)
                original = copy
                post.blit(input, copy)
            }
            owned = null // process consumes the lease, including on failure
            post.process(input, command.filter, region, screenTransform, !transparent && !remap)
                .also { owned = it.image }
        } finally {
            restore()
        }
        if (!output.applied) return
        val result = output.image
        UiTextureEffects.drawTexturedRegion(
            result.texture, rect.width, rect.height, transform, command.opacity,
            region.x, 1f - region.y, region.x + region.extentX, 1f - region.y - region.extentY,
            flipY = false,
            textureWidth = result.width, textureHeight = result.height, subdivisions = layerTextureSubdivisions(transform),
            maskRadius = command.radius, maskScale = result.width * region.extentX / rect.width,
            replaceBackdrop = transparent, original = original?.texture ?: 0,
        )
    } finally {
        original?.let(pool::release)
        owned?.let(pool::release)
    }
}

private fun mapBackdrop(
    pool: UiFramebufferPool, capture: UiFramebuffer, rect: UiRect, padding: Float, scale: Float,
    transform: UiMatrix4, bounds: ScissorBounds, sx: Float, sy: Float, opaque: Boolean,
): UiFramebuffer {
    val width = rect.width + 2 * padding
    val height = rect.height + 2 * padding
    val image = pool.acquire(ceil(width * scale).toInt(), ceil(height * scale).toInt(), capture)
    try {
        image.bind()
        uiWriteAlpha(true)
        configureLayerProjection(width, height)
        val uv = UiMatrix4.scale(1f / bounds.width, 1f / bounds.height, 1f) *
            UiMatrix4.translation(-bounds.x.toFloat(), -bounds.y.toFloat(), 0f) *
            UiMatrix4.scale(sx, sy, 1f) * transform.translated(-padding, -padding)
        UiTextureEffects.mapBackdrop(capture, width, height, uv, opaque)
        return image
    } catch (failure: Throwable) {
        pool.release(image)
        throw failure
    }
}
