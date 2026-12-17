package ru.hollowhorizon.hollowengine.client.ui.render

import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.style.MaskChannel
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterMask
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterMask.Input
import ru.hollowhorizon.hollowengine.common.ui.scene.TextureSource

/** Both inputs are unchanged until the entire filter (including both blur axes) has finished. */
internal class UiFilterCompositor(
    private val pool: UiFramebufferPool,
    private val profile: UiMaskProfile,
    private val location: (String) -> ResourceLocation?,
) {
    fun blend(
        source: UiFramebuffer, filtered: UiFramebuffer, mask: UiFilterMask, region: PostRegion, opaque: Boolean,
    ): UiFramebuffer? {
        val shader = ShaderMaterials.filterMaskProgram() ?: return null
        val input = mask.input
        val weight = when (input) {
            is Input.Image -> {
                val path = (input.source as? TextureSource.Asset)?.location ?: return null
                val id = location(path) ?: return null
                if (id == MissingTextureAtlasSprite.getLocation()) return null
                val manager = Minecraft.getInstance().textureManager
                manager.getTexture(id).takeUnless { it === manager.getTexture(MissingTextureAtlasSprite.getLocation()) }?.id
                    ?: return null
            }
            is Input.Gradient -> profile.upload(input.profile.stops)
            Input.SourceAlpha -> source.texture
        }
        val target = pool.acquire(source.width, source.height, source)
        try {
            target.bind()
            disableScissor()
            uiWriteAlpha(true)
            RenderSystem.disableDepthTest()
            RenderSystem.disableBlend()
            drawScreenQuad(shader) { bound ->
                bound.setSampler("Source", source.texture)
                bound.setSampler("Filtered", filtered.texture)
                bound.setSampler("Weight", weight)
                bound.safeGetUniform("SourceOpaque").set(if (opaque) 1f else 0f)
                bound.safeGetUniform("SourceRect").set(region.x, region.y, region.extentX, region.extentY)
                bound.safeGetUniform("LogicalSize").set(region.width, region.height)
                val mode = when (input) {
                    Input.SourceAlpha -> 0f
                    is Input.Image -> 1f
                    is Input.Gradient -> if (input.radial) 3f else 2f
                }
                val gradient = (input as? Input.Gradient)?.profile
                bound.safeGetUniform("MaskParams").set(mode, gradient?.angle ?: 0f,
                    gradient?.stops?.size?.toFloat() ?: 0f, if (mask.inverted) 1f else 0f)
                bound.safeGetUniform("Limits").set(mask.low, mask.high)
                val channel = bound.safeGetUniform("Channel")
                when ((input as? Input.Image)?.channel ?: MaskChannel.ALPHA) {
                    MaskChannel.RED -> channel.set(1f, 0f, 0f, 0f)
                    MaskChannel.GREEN -> channel.set(0f, 1f, 0f, 0f)
                    MaskChannel.BLUE -> channel.set(0f, 0f, 1f, 0f)
                    MaskChannel.ALPHA -> channel.set(0f, 0f, 0f, 1f)
                    MaskChannel.LUMINANCE -> channel.set(0.2126f, 0.7152f, 0.0722f, 0f)
                }
            }
            return target
        } catch (failure: Throwable) {
            pool.release(target)
            throw failure
        } finally {
            configureUiBlend()
        }
    }
}
