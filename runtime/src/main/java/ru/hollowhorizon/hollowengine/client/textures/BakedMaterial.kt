package ru.hollowhorizon.hollowengine.client.textures

import net.minecraft.resources.ResourceLocation
import org.lwjgl.opengl.GL33.*
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.common.models.MaterialInstance
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import java.util.EnumSet

/** Straight sRGB color, tangent-space normal, roughness/metallic in RG, and linear HDR emission. */
internal enum class BakeChannel(val key: String, val format: Int, val bytes: Int) {
    COLOR(MaterialInstance.COLOR, GL_RGBA8, 4),
    NORMAL(MaterialInstance.NORMAL, GL_RGBA8, 4),
    SURFACE(MaterialInstance.SURFACE, GL_RG8, 2),
    EMISSION(MaterialInstance.EMISSION, GL_RGBA16F, 8);

    val symbol = "he_out_$key"
    val attachment = GL_COLOR_ATTACHMENT0 + ordinal
}

internal class BakedMaterial(
    private val images: Map<BakeChannel, ResourceLocation>,
    private val writes: MaterialWrites,
    val dynamic: Boolean,
    val revision: Long,
    val allocation: BakeAllocation,
) {
    val color get() = images[BakeChannel.COLOR]
    val normal get() = images[BakeChannel.NORMAL]
    val surface get() = images[BakeChannel.SURFACE]
    val emission get() = images[BakeChannel.EMISSION]?.takeIf { writes.emission }
    val writesColor get() = writes.color
    val writesRoughness get() = writes.roughness
    val writesMetallic get() = writes.metallic
    val unlit get() = writes.unlit

    operator fun get(channel: BakeChannel) = images[channel]
}

internal class MaterialWrites(code: ShaderGraphCode, spec: MaterialSpec) {
    val unlit = code.shading == ShaderNodeLibrary.UNLIT

    private fun MaterialSpec.hasImage(key: String) = when (val input = textures[key]) {
        is TextureSource.Output -> true
        is TextureSource.Asset -> input.location.isNotBlank()
        null -> false
    }

    /** Passing a base surface straight through the BSDF only writes the configured channels. */
    private fun ShaderGraphCode.writes(name: String, inherited: ShaderInput, supplied: Boolean): Boolean =
        if (directInputs[name] == inherited) supplied else name in linkedOutputs

    val color = code.writes(SurfaceOutputs.COLOR, ShaderInput.BASE_COLOR,
        spec.hasImage(ModelProperties.ALBEDO) || ModelProperties.TINT in spec.colors || ModelProperties.TINT in spec.vectors)
    val roughness = code.writes(ModelProperties.ROUGHNESS, ShaderInput.BASE_ROUGHNESS,
        ModelProperties.ROUGHNESS in spec.arguments || spec.hasImage(ModelProperties.METALLIC_ROUGHNESS_MAP))
    val metallic = code.writes(ModelProperties.METALLIC, ShaderInput.BASE_METALLIC,
        ModelProperties.METALLIC in spec.arguments || spec.hasImage(ModelProperties.METALLIC_ROUGHNESS_MAP))
    val emission = code.writes(SurfaceOutputs.EMISSION, ShaderInput.BASE_EMISSION,
        ModelProperties.EMISSION in spec.colors || ModelProperties.EMISSION in spec.vectors ||
            spec.hasImage(ModelProperties.EMISSION_MAP))
}

internal class BakeDemand {
    var raster: RasterSize? = null
    lateinit var allocation: BakeAllocation
    var width = 0
        private set
    var height = 0
        private set
    // A matched camera must preserve its logical aspect when the bake budget reduces either axis.
    val inputWidth get() = minOf(minOf(width, allocation.width).toLong(),
        (width.toLong() * allocation.height / height).coerceAtLeast(1)).toInt()
    val inputHeight get() = minOf(minOf(height, allocation.height).toLong(),
        (height.toLong() * allocation.width / width).coerceAtLeast(1)).toInt()
    val channels: MutableSet<BakeChannel> = EnumSet.noneOf(BakeChannel::class.java)
    var surface = false
        private set

    fun limit(maximum: Int) {
        width = minOf(width, maximum)
        height = minOf(height, maximum)
    }

    fun request(width: Int, height: Int, output: BakeChannel?) {
        require(width > 0 && height > 0)
        this.width = maxOf(this.width, width)
        this.height = maxOf(this.height, height)
        if (output == null) surface = true else channels.add(output)
    }

    fun include(demand: BakeDemand, writes: MaterialWrites) {
        width = maxOf(width, demand.width)
        height = maxOf(height, demand.height)
        channels.addAll(demand.channels)
        if (demand.surface) {
            channels.add(BakeChannel.COLOR)
            if (writes.roughness || writes.metallic) channels.add(BakeChannel.SURFACE)
            if (writes.emission) channels.add(BakeChannel.EMISSION)
        }
    }
}
