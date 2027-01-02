package ru.hollowhorizon.hollowengine.common.vfx

import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.api.schema.SchemaCopyable
import ru.hollowhorizon.hollowengine.api.SchemaType
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.common.models.MaterialBlend
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.models.MaterialState
import ru.hollowhorizon.hollowengine.generated.Assets

/**
 * The part of the texture a surface shows, in 0..1 texture coordinates.
 *
 * The whole texture by default. A sprite that shares its file with others picks its own corner here;
 * a flipbook is cut out of this region by the frame-atlas module, so the two work together.
 */
@Serializable
@SchemaType
data class VfxUvRect(
    val u0: Float = 0f,
    val v0: Float = 0f,
    val u1: Float = 1f,
    val v1: Float = 1f,
) {
    val width: Float get() = u1 - u0
    val height: Float get() = v1 - v0

    companion object {
        val FULL = VfxUvRect()
    }
}

/** Shape-specific sampling and simulation settings, independent of the bound graph. */
@Serializable
@SchemaType
data class VfxSurfaceOptions(
    val uv: VfxUvRect = VfxUvRect.FULL,
    val softness: Float = 0f,
)

internal const val UNLIT_MATERIAL = Assets.Hollowengine.Materials.UNLIT_ID
internal const val PARTICLE_TEXTURE = Assets.Hollowengine.Textures.Particle.CIRCLE_ID

internal fun particleMaterial(texture: String = PARTICLE_TEXTURE, blend: MaterialBlend = MaterialBlend.BLEND) =
    MaterialSpec(graph = UNLIT_MATERIAL, textures = mapOf(MaterialSpec.ALBEDO to TextureSource.Asset(texture)),
        state = MaterialState(blend = blend, cull = false, depthTest = true, depthWrite = false))

/**
 * A uniform a shader declares, and what the effect writes into it every frame.
 */
@Serializable
@SchemaType
data class VfxUniformSpec(
    val name: String = "",
    val value: VfxUniformValue = VfxUniformValue.Scalar(),
)

/** What a uniform holds. A vector also fills a `vec2`, a color a `vec4`. */
@Serializable
sealed interface VfxUniformValue : SchemaCopyable {
    fun sources(): List<String>

    fun constants(): FloatArray

    @Serializable
    @SerialName("float")
    @SchemaType
    data class Scalar(val value: VfxValue = VfxValue.ZERO) : VfxUniformValue {
        override fun sources() = value.sources()
        override fun constants() = floatArrayOf(value.constantOr(0f))
    }

    @Serializable
    @SerialName("vector")
    @SchemaType
    data class Vector(val value: VfxVec3Value = VfxVec3Value.ZERO) : VfxUniformValue {
        override fun sources() = value.sources()
        override fun constants() = value.constants()
    }

    @Serializable
    @SerialName("color")
    @SchemaType
    data class Color(val value: VfxColorValue = VfxColorValue.WHITE) : VfxUniformValue {
        override fun sources() = value.sources()
        override fun constants() = value.constants()
    }
}

/** A texture bound to a sampler the shader declares. */
@Serializable
@SchemaType
data class VfxSamplerSpec(
    val name: String = "",
    val texture: String = "",
)
