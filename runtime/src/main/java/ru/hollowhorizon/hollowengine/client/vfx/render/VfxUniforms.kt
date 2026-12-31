package ru.hollowhorizon.hollowengine.client.vfx.render

import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.ShaderInstance
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite
import ru.hollowhorizon.hollowengine.client.models.internal.ModelTexture
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.shadergraph.ModelProperties
import ru.hollowhorizon.hollowengine.client.shadergraph.propertyUniform
import ru.hollowhorizon.hollowengine.client.vfx.*
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.utils.MutableColor
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.VfxSamplerSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxUniformSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxUniformValue

/**
 * The uniforms and textures one draw hands its shader, evaluated for this frame.
 */
class VfxUniformValues(
    private val shader: String,
    private val names: Array<String>,
    private val values: FloatArray,
    private val samplers: List<VfxSamplerSpec>,
    private val inherited: MaterialSpec? = null,
) {
    internal fun emits(): Boolean {
        val strength = names.indexOf(ModelProperties.EMISSION_STRENGTH)
        val multiplier = if (strength >= 0) values[strength * 4]
            else inherited?.arguments?.get(ModelProperties.EMISSION_STRENGTH) ?: ModelProperties.DEFAULT_EMISSION_STRENGTH
        if (multiplier <= 0f) return false
        val index = names.indexOf(ModelProperties.EMISSION)
        if (index >= 0) return (0..2).any { values[index * 4 + it] > 0f }
        val color = inherited?.colors?.get(ModelProperties.EMISSION)
        if (color != null) return color.r > 0f || color.g > 0f || color.b > 0f
        return inherited?.vectors?.get(ModelProperties.EMISSION)?.take(3)?.any { it > 0f } == true
    }

    /**
     * Sets every uniform the shader declares for the author: to what this draw evaluated, or to the
     * default, since the shader still holds whatever the previous draw with it left there. A sampler
     * the effect names no texture for shows the default texture of its declaration, if it has one.
     */
    fun apply(program: ShaderInstance) {
        val declaration = VfxShaderDeclarations.of(shader)
        declaration?.uniforms?.forEach { uniform ->
            val index = names.indexOf(uniform.name)
            val glsl = declaration.glslName(uniform.name)
            if (index >= 0) set(program, glsl, uniform.isInt, index * 4, values)
            else bindDefault(program, glsl, uniform)
        }
        if (!VfxGraphMaterials.isGraph(shader)) names.forEachIndexed { index, name ->
            if (declaration?.uniform(name) == null) set(program, name, false, index * 4, values)
        }

        val textures = Minecraft.getInstance().textureManager
        val named = samplers.filter { it.name.isNotBlank() && it.texture.isNotBlank() }.associate { it.name to it.texture }
        if (VfxGraphMaterials.isGraph(shader) && declaration != null) {
            for (name in declaration.samplers) {
                val path = named[name] ?: (inherited?.textures?.get(name) as? TextureSource.Asset)?.location ?: declaration.samplerDefaults[name]
                val fallback = when (name) {
                    ModelProperties.NORMAL_MAP -> PbrMaterial.MISSING_NORMAL
                    ModelProperties.METALLIC_ROUGHNESS_MAP, ModelProperties.OCCLUSION_MAP, ModelProperties.EMISSION_MAP -> Mesh.WHITE_TEXTURE.rl
                    else -> MissingTextureAtlasSprite.getLocation()
                }
                program.setSampler(propertyUniform(name), (ModelTexture.parse(path) ?: ModelTexture.of(fallback)).textureId())
            }
        } else {
            for (name in declaration?.samplers.orEmpty()) {
                val path = (inherited?.textures?.get(name) as? TextureSource.Asset)?.location ?: continue
                ModelTexture.parse(path)?.let { program.setSampler(name, it.textureId()) }
            }
            for ((name, texture) in named) program.setSampler(name, textures.getTexture(texture.rl).id)
        }
    }

    private fun bindDefault(program: ShaderInstance, name: String, input: VfxShaderUniform) {
        val scalar = inherited?.arguments?.get(input.name)
        val vector = inherited?.vectors?.get(input.name)
        val color = inherited?.colors?.get(input.name)
        when {
            scalar != null && input.count == 1 && input.isInt -> program.safeGetUniform(name).set(scalar.toInt())
            scalar != null && input.count == 1 -> program.safeGetUniform(name).set(scalar)
            color != null && input.count in 3..4 -> program.safeGetUniform(name).setSafe(color.r, color.g, color.b, color.a)
            vector != null && vector.size == input.count && input.count in 2..4 -> program.safeGetUniform(name).setSafe(
                vector[0], vector[1], vector.getOrElse(2) { 0f }, vector.getOrElse(3) { 0f },
            )
            else -> set(program, name, input.isInt, 0, input.defaults.copyOf(4))
        }
    }

    private fun set(program: ShaderInstance, name: String, whole: Boolean, at: Int, from: FloatArray) {
        val uniform = program.safeGetUniform(name)
        if (whole) {
            uniform.setSafe(from[at].toInt(), from[at + 1].toInt(), from[at + 2].toInt(), from[at + 3].toInt())
        } else {
            uniform.setSafe(from[at], from[at + 1], from[at + 2], from[at + 3])
        }
    }
}

/**
 * Reads what the author wrote into the uniforms of [shader], with the timeline over it, once per
 * frame for the node that owns them.
 */
class VfxUniformBinding(
    private val shader: String,
    uniforms: List<VfxUniformSpec>,
    private val samplers: List<VfxSamplerSpec>,
    node: VfxBehaviorComponent<*>,
) {
    private val authored = uniforms.filter { it.name.isNotBlank() }
    private val names = authored.map { it.name }.toTypedArray()

    /** Writes one uniform, four floats at [at], for the frame [context] describes. */
    private fun interface Reader {
        fun read(context: VfxEvalContext, into: FloatArray, at: Int)
    }

    private val readers: List<Reader> = authored.map { uniform -> reader(uniform, node) }

    fun evaluate(context: VfxEvalContext): VfxUniformValues {
        val values = FloatArray(names.size * 4)
        readers.forEachIndexed { index, reader -> reader.read(context, values, index * 4) }
        return VfxUniformValues(shader, names, values, samplers)
    }

    private fun reader(uniform: VfxUniformSpec, node: VfxBehaviorComponent<*>): Reader {
        val salt = uniform.name.hashCode()
        val expressions = node.expressions
        return when (val value = uniform.value) {
            is VfxUniformValue.Scalar -> scalarReader(
                VfxSamplers.scalar(value.value, expressions, 0f, VfxRangeMode.PER_PARTICLE, salt)
            )

            is VfxUniformValue.Vector -> vectorReader(
                VfxSamplers.vec3(value.value, expressions, 0f, VfxRangeMode.PER_PARTICLE, salt)
            )

            is VfxUniformValue.Color -> colorReader(VfxSamplers.color(value.value, expressions, salt))
        }
    }

    private fun scalarReader(sampler: VfxFloatSampler) = Reader { context, into, at -> into[at] = sampler.eval(context) }

    private fun vectorReader(sampler: VfxVec3Sampler): Reader {
        val scratch = MutableVec3f()
        return Reader { context, into, at ->
            sampler.eval(context, scratch)
            into[at] = scratch.x
            into[at + 1] = scratch.y
            into[at + 2] = scratch.z
        }
    }

    private fun colorReader(sampler: VfxColorSampler): Reader {
        val scratch = MutableColor(1f, 1f, 1f, 1f)
        return Reader { context, into, at ->
            sampler.eval(context, scratch)
            into[at] = scratch.r
            into[at + 1] = scratch.g
            into[at + 2] = scratch.b
            into[at + 3] = scratch.a
        }
    }
}
