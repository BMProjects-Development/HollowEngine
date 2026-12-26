package ru.hollowhorizon.hollowengine.client.models.internal

import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.resources.ResourceLocation
import org.lwjgl.opengl.GL33
import ru.hollowhorizon.hollowengine.HollowEngine.MODID
import ru.hollowhorizon.hollowengine.bridge.client.ShaderSamplers
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.MaterialBindContext
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.RenderMaterial
import ru.hollowhorizon.hollowengine.client.utils.toTexture
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.rl

private const val NORMAL_SAMPLER = "normals"
private const val SPECULAR_SAMPLER = "specular"
internal val MATERIAL_SAMPLERS = listOf(NORMAL_SAMPLER, SPECULAR_SAMPLER)

/**
 * Standard PBR surface material used by imported models and `.pbr` material assets.
 *
 * The name is how everything else addresses it: `.hemeta` renames it, and the materials of an entity
 * are keyed by it. Models that name nothing get `material_0`, `material_1`, and so on.
 */
data class PbrMaterial(
    var name: String = "",
    var color: Color = Color(1f, 1f, 1f, 1f),
    var texture: ModelTexture = ModelTexture.MISSING,
    var normalTexture: ResourceLocation = MISSING_NORMAL,
    var specularTexture: ResourceLocation = MISSING_SPECULAR,
    var doubleSided: Boolean = false,
    var blend: Blend = Blend.OPAQUE,
    var emissive: Boolean = false,
) : RenderMaterial {
    enum class Blend { OPAQUE, BLEND, ADDITIVE }

    override val isTranslucent: Boolean get() = blend != Blend.OPAQUE

    fun copyForInstance(): PbrMaterial = copy(color = Color(color))

    internal fun forDraw(opacity: Float, wireframe: Boolean): PbrMaterial {
        val material = withOpacity(opacity)
        return if (wireframe) material.copy(texture = ModelTexture.MISSING) else material
    }

    private fun withOpacity(opacity: Float): PbrMaterial = if (opacity >= 1f) this else copy(
        color = Color(color.rgb, color.a * opacity),
        blend = if (blend == Blend.OPAQUE) Blend.BLEND else blend,
        doubleSided = true,
    )

    override fun bind(context: MaterialBindContext) {
        val shader = context.shader
        if (context.colorLocation != -1) {
            GL33.glVertexAttrib4f(context.colorLocation, color.r, color.g, color.b, color.a)
        }

        if (shader is ShaderSamplers) {
            val textures = shader.`hollowengine$samplers`().`hollowengine$layout`().textures
            textures[NORMAL_SAMPLER]?.let { bindExtraMap(it, normalTexture) }
            textures[SPECULAR_SAMPLER]?.let { bindExtraMap(it, specularTexture) }
        }

        RenderSystem.activeTexture(COLOR_MAP_INDEX)
        RenderSystem.bindTexture(texture.textureId())

        if (doubleSided) RenderSystem.disableCull() else RenderSystem.enableCull()

        when (blend) {
            Blend.OPAQUE -> RenderSystem.disableBlend()
            Blend.BLEND -> {
                RenderSystem.enableBlend()
                RenderSystem.defaultBlendFunc()
            }
            Blend.ADDITIVE -> {
                RenderSystem.enableBlend()
                RenderSystem.blendFunc(GL33.GL_SRC_ALPHA, GL33.GL_ONE)
            }
        }
    }

    override fun clear(context: MaterialBindContext) = Unit

    private fun bindExtraMap(unit: Int, map: ResourceLocation) {
        RenderSystem.activeTexture(COLOR_MAP_INDEX + unit)
        RenderSystem.bindTexture(map.toTexture().id)
    }

    companion object {
        val MISSING_TEXTURE = "$MODID:default_color_map".rl
        val MISSING_NORMAL = "$MODID:default_normal_map".rl
        val MISSING_SPECULAR = "$MODID:default_specular_map".rl
    }
}
