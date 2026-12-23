package ru.hollowhorizon.hollowengine.client.ui.render

import com.mojang.blaze3d.platform.NativeImage
import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.ShaderInstance
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite
import net.minecraft.resources.ResourceLocation
import org.joml.Matrix4f
import org.lwjgl.opengl.GL30
import kotlin.math.ceil
import kotlin.math.max
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.MaterialBinding
import ru.hollowhorizon.hollowengine.client.ui.UiMatrix4
import ru.hollowhorizon.hollowengine.client.ui.style.*

internal class PostOutput(val image: UiFramebuffer, val applied: Boolean)

/** Only isolated, tightly sized textures can enter a user program, never the shared atlas. */
internal class UiPostProcessor(private val pool: UiFramebufferPool) : AutoCloseable {
    private val profile = UiMaskProfile()
    private val compositor = UiFilterCompositor(pool, profile, ::location)
    private var transparent: DynamicTexture? = null

    override fun close() {
        transparent?.close()
        transparent = null
        profile.close()
    }

    private fun emptySampler(): Int =
        (transparent ?: DynamicTexture(NativeImage(1, 1, true)).also { transparent = it }).id

    private var images: Map<String, ResourceLocation> = emptyMap()

    fun prepareImages(requests: Map<String, () -> ResourceLocation?>) {
        images = if (requests.isEmpty()) emptyMap() else requests.mapValues { (_, read) ->
            read() ?: MissingTextureAtlasSprite.getLocation()
        }
    }

    fun location(path: String): ResourceLocation? = images[path] ?: ResourceLocation.tryParse(path)

    var panel: UiPanelView? = null
    var seconds = 0f
    var screenWidth = 1f
    var screenHeight = 1f

    /** Consumes the source lease and returns the last image. The caller releases the result. */
    fun process(
        source: UiFramebuffer, chain: UiFilterChain, region: PostRegion,
        transform: UiMatrix4, opaque: Boolean = false,
    ): PostOutput {
        var current = source
        var applied = false
        try {
            for ((index, effect) in chain.effects.withIndex()) {
                if (!effect.requiresLayer) continue
                val solid = opaque && !applied
                val mask = chain.masks.getOrNull(index)
                val filtered = when (effect) {
                    is UiFilterEffect.Shader -> shaderPass(current, effect, region, transform, solid)
                    is UiFilterEffect.Blur -> blur(current, effect.radius, region, transform, solid, preserve = mask != null)
                    is UiFilterEffect.Grayscale -> shaderPass(current, UiFilterPresets.material(effect), region, transform, solid)
                    is UiFilterEffect.LinearMask -> maskPass(current, effect, region, transform, solid)
                } ?: continue
                val result = if (mask == null) filtered else try {
                    compositor.blend(current, filtered, mask, region, solid) ?: continue
                } finally {
                    pool.release(filtered)
                }
                if (current !== result) pool.release(current)
                current = result
                applied = true
            }
            return PostOutput(current, applied)
        } catch (failure: Throwable) {
            pool.release(current)
            throw failure
        }
    }

    fun maskPass(
        source: UiFramebuffer, effect: UiFilterEffect.LinearMask, region: PostRegion,
        transform: UiMatrix4, opaque: Boolean, destination: UiFramebuffer? = null,
    ): UiFramebuffer? {
        if (!effect.requiresLayer) return null
        return shaderPass(source, UiFilterPresets.material(effect), region, transform, opaque, destination,
            mapOf("Stops" to profile.upload(effect.stops)))
    }

    /** Downsample only this blur. Later materials still see the original resolution. */
    private fun blur(
        source: UiFramebuffer, radius: Float, region: PostRegion, transform: UiMatrix4, opaque: Boolean, preserve: Boolean,
    ): UiFramebuffer? {
        val scale = max(source.width * region.extentX / region.width, source.height * region.extentY / region.height)
        val divisor = gaussianDownsampleFactor(radius * scale)
        val input = if (divisor == 1) source else pool.acquire(
            ceil(source.width / divisor.toFloat()).toInt(), ceil(source.height / divisor.toFloat()).toInt(), source,
        )
        try {
            if (input !== source) blit(source, input)
            val horizontal = shaderPass(input, UiFilterPresets.blurMaterial(radius, 1f, 0f), region, transform, opaque) ?: return null
            try {
                val vertical = UiFilterPresets.blurMaterial(radius, 0f, 1f)
                if (preserve) return shaderPass(horizontal, vertical, region, transform, false)
                shaderPass(horizontal, vertical, region, transform, false, input) ?: return null
                if (input !== source) blit(input, source)
                return source
            } finally {
                pool.release(horizontal)
            }
        } finally {
            if (input !== source) pool.release(input)
        }
    }

    fun blit(source: UiFramebuffer, target: UiFramebuffer) {
        disableScissor()
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, source.framebuffer)
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, target.framebuffer)
        GL30.glBlitFramebuffer(0, 0, source.width, source.height, 0, 0, target.width, target.height,
            GL30.GL_COLOR_BUFFER_BIT, GL30.GL_LINEAR)
    }

    fun shaderPass(
        source: UiFramebuffer, material: UiFilterEffect.Shader, region: PostRegion, transform: UiMatrix4, opaque: Boolean,
        destination: UiFramebuffer? = null, samplers: Map<String, Int> = emptyMap(),
    ): UiFramebuffer? {
        val location = material.name
        if (location.isBlank()) return null
        val code = ShaderMaterials.code(location) ?: return null
        val view = panel
        val unavailable = code.inputs - (view?.available(code.inputs) ?: WorldPostInputs.available(code.inputs))
        if (unavailable.isNotEmpty()) {
            ShaderMaterials.warn(location, "Unavailable inputs: ${unavailable.joinToString()}")
            return null
        }
        val shader = ShaderMaterials.postProgram(location) ?: return null
        val screen = view?.let { Matrix4f(it.toScreen) } ?: Matrix4f().scaling(1f / screenWidth, 1f / screenHeight, 1f)
        screen.mul(transform.toMatrix4f()).scale(region.width, region.height, 1f)
        val target = destination ?: pool.acquire(source.width, source.height, source)
        check(target !== source)
        var rendered = false
        try {
            target.bind()
            disableScissor()
            uiWriteAlpha(true)
            RenderSystem.disableDepthTest()
            RenderSystem.disableBlend()
            drawScreenQuad(shader) { bound ->
                bound.bindSource(source.texture, source.width, source.height, region, opaque, true, screen)
                if (code.inputs.any { it in worldInputs }) {
                    if (view == null) WorldPostInputs.bind(bound) else view.bind(bound)
                }
                val time = material.clock?.seconds ?: seconds
                bound.safeGetUniform("ShaderTime").set(time)
                bindProperties(bound, code.properties, material, time, samplers)
            }
            rendered = true
            return target
        } catch (e: Exception) {
            ShaderMaterials.warn(location, e.message ?: "Could not render material")
            return null
        } finally {
            if (!rendered && destination == null) pool.release(target)
            configureUiBlend()
        }
    }

    private fun bindProperties(
        shader: ShaderInstance, properties: List<ShaderGraphProperty>, material: UiFilterEffect.Shader,
        time: Float, samplers: Map<String, Int>,
    ) {
        val usage = ShaderMaterials.read(material.name)?.usage
        val scalars = if (material.bindings.isEmpty()) material.arguments else material.arguments.toMutableMap().apply {
            for ((key, binding) in material.bindings) {
                if (binding is MaterialBinding.Scalar) binding.read(time).takeIf(Float::isFinite)?.let { put(key, it) }
            }
        }
        for (property in properties) {
            val name = property.name
            val binding = material.bindings[name]?.takeIf { it.accepts(property.type) }
            val glsl = propertyUniform(name)
            when (property.type) {
                ShaderType.TEXTURE -> {
                    if (usage?.active(name, scalars) == false) {
                        shader.setSampler(glsl, emptySampler())
                        continue
                    }
                    val supplied = samplers[name]
                    if (supplied != null) {
                        shader.setSampler(glsl, supplied)
                        continue
                    }
                    val path = ((binding as? MaterialBinding.Texture)?.read?.invoke(time) ?: material.textures[name]).orEmpty()
                        .ifBlank { property.texture }
                    val id = path.takeIf(String::isNotBlank)?.let(::location)
                        ?: MissingTextureAtlasSprite.getLocation()
                    shader.setSampler(glsl, Minecraft.getInstance().textureManager.getTexture(id).id)
                }
                ShaderType.FLOAT -> shader.safeGetUniform(glsl).set(
                    scalars[name] ?: property.default.firstOrNull() ?: 0f
                )
                else -> {
                    val color = (binding as? MaterialBinding.Color)?.read?.invoke(time)
                        ?: material.colors[name]?.takeIf { property.type.width >= 3 }
                    val vector = ((binding as? MaterialBinding.Vector)?.read?.invoke(time) ?: material.vectors[name])
                        ?.takeIf { it.size == property.type.width && it.all(Float::isFinite) } ?: property.defaults()
                    shader.safeGetUniform(glsl).setSafe(
                        color?.red ?: vector[0], color?.green ?: vector[1],
                        color?.blue ?: vector.getOrElse(2) { 0f }, color?.alpha ?: vector.getOrElse(3) { 0f },
                    )
                }
            }
        }
    }
}
