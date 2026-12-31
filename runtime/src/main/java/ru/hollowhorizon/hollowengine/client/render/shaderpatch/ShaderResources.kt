package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import org.joml.*
import org.lwjgl.opengl.GL33.*
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslPlacement
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage
import kotlin.reflect.KClass

sealed interface ShaderResource

fun interface ShaderBinder : ShaderResource {
    fun link(bindings: ShaderBindings): Runnable?
}

/** A required input shared by the GLSL declaration and the host's link-time validation. */
sealed class ShaderInput(
    val name: String,
    val type: String,
    internal val glType: Int,
    internal val attribute: Boolean,
    val count: Int,
) : ShaderResource {
    init {
        require(name.isNotBlank() && count > 0) { "Invalid shader input: $name[$count]" }
    }

    override fun toString() = name
}

sealed class ShaderSampler(name: String, type: String, glType: Int) :
    ShaderInput(name, type, glType, false, 1)

class TextureSampler internal constructor(name: String) :
    ShaderSampler(name, "sampler2D", GL_SAMPLER_2D)

internal class VolumeSampler(name: String) : ShaderSampler(name, "sampler3D", GL_SAMPLER_3D)

class ShadowArraySampler internal constructor(name: String) :
    ShaderSampler(name, "sampler2DArrayShadow", GL_SAMPLER_2D_ARRAY_SHADOW)

class TextureArraySampler internal constructor(name: String) :
    ShaderSampler(name, "sampler2DArray", GL_SAMPLER_2D_ARRAY)

enum class BufferSampleType(internal val glsl: String, internal val gl: Int) {
    FLOAT("samplerBuffer", GL_SAMPLER_BUFFER),
    INT("isamplerBuffer", GL_INT_SAMPLER_BUFFER),
    UINT("usamplerBuffer", GL_UNSIGNED_INT_SAMPLER_BUFFER),
}

class BufferSampler internal constructor(
    name: String, val minimumTexels: Int, sampleType: BufferSampleType = BufferSampleType.FLOAT,
) : ShaderSampler(name, sampleType.glsl, sampleType.gl) {
    init { require(minimumTexels > 0) }
}

class ShaderParameter<T : Any> internal constructor(
    name: String, type: String, glType: Int, attribute: Boolean, count: Int,
) : ShaderInput(name, type, glType, attribute, count)

@PublishedApi
internal fun <T : Any> shaderParameter(name: String, type: KClass<T>, attribute: Boolean, count: Int): ShaderParameter<T> {
    val (glsl, gl) = when (type) {
        Int::class -> "int" to GL_INT
        Float::class -> "float" to GL_FLOAT
        Boolean::class -> "bool" to GL_BOOL
        Vector2f::class, Vector2fc::class -> "vec2" to GL_FLOAT_VEC2
        Vector3f::class, Vector3fc::class -> "vec3" to GL_FLOAT_VEC3
        Vector4f::class, Vector4fc::class -> "vec4" to GL_FLOAT_VEC4
        Vector2i::class, Vector2ic::class -> "ivec2" to GL_INT_VEC2
        Vector3i::class, Vector3ic::class -> "ivec3" to GL_INT_VEC3
        Vector4i::class, Vector4ic::class -> "ivec4" to GL_INT_VEC4
        Matrix2f::class, Matrix2fc::class -> "mat2" to GL_FLOAT_MAT2
        Matrix3f::class, Matrix3fc::class -> "mat3" to GL_FLOAT_MAT3
        Matrix4f::class, Matrix4fc::class -> "mat4" to GL_FLOAT_MAT4
        else -> error("Unsupported shader parameter type: $type")
    }
    require(!attribute || gl != GL_BOOL) { "Boolean vertex attributes are not supported" }
    return ShaderParameter(name, glsl, gl, attribute, count)
}

fun GlslStage.declare(vararg inputs: ShaderInput, placement: GlslPlacement = GlslPlacement.BEFORE_FUNCTIONS) {
    for (input in inputs) {
        if (input.attribute) vertexInput(input.type, input.name, placement)
        else uniform(input.type, input.name, input.count.takeIf { it > 1 }, placement)
    }
}
