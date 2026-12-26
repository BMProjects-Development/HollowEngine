package ru.hollowhorizon.hollowengine.client.models.internal.rendering

import net.minecraft.client.renderer.ShaderInstance
import org.lwjgl.opengl.GL33
import org.lwjgl.opengl.GL40
import org.lwjgl.system.MemoryStack
import ru.hollowhorizon.hollowengine.LOGGER
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.StaticGeometry.Companion.SLOT_ATTRIBUTE
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.StaticGeometry.Companion.SLOT_COUNT_UNIFORM
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.StaticGeometry.Companion.TRANSFORMS_UNIFORM
import java.util.IdentityHashMap

/** The host assigns its samplers on the first shader application, after linking. */
internal class InstancingInputs private constructor(
    val slot: Int,
    val slotCount: Int,
    val transforms: Int,
    val textureUnit: Int,
) {
    companion object {
        private val byShader = IdentityHashMap<ShaderInstance, InstancingInputs?>()

        fun invalidate(shaders: Collection<ShaderInstance>? = null) {
            if (shaders == null) byShader.clear() else shaders.forEach(byShader::remove)
        }

        fun unsupported(shader: ShaderInstance) = shader in byShader && byShader[shader] == null

        fun applied(shader: ShaderInstance): InstancingInputs? {
            if (shader in byShader) return byShader[shader]
            val id = shader.id
            val slot = GL33.glGetAttribLocation(id, SLOT_ATTRIBUTE)
            val count = GL33.glGetUniformLocation(id, SLOT_COUNT_UNIFORM)
            val transforms = GL33.glGetUniformLocation(id, TRANSFORMS_UNIFORM)
            val inputs = resolve(slot, count, transforms, GL33.glGetInteger(GL33.GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS)) {
                occupiedTextureUnits(id, transforms)
            }
            if (inputs == null) {
                LOGGER.warn("No compatible instance inputs or free sampler for {}. Drawing individual slots.", shader.name)
            }
            byShader[shader] = inputs
            return inputs
        }

        internal fun resolve(
            slot: Int, count: Int, transforms: Int, capacity: Int, occupied: () -> Set<Int>,
        ): InstancingInputs? {
            if (slot < 0 || count < 0 || transforms < 0) return null
            val reserved = occupied()
            val free = (0 until capacity).lastOrNull { it !in reserved } ?: return null
            return InstancingInputs(slot, count, transforms, free)
        }
    }
}

private fun occupiedTextureUnits(program: Int, transforms: Int): Set<Int> = buildSet {
    MemoryStack.stackPush().use { stack ->
        val size = stack.mallocInt(1)
        val type = stack.mallocInt(1)
        val maxLength = GL33.glGetProgrami(program, GL33.GL_ACTIVE_UNIFORM_MAX_LENGTH)
        repeat(GL33.glGetProgrami(program, GL33.GL_ACTIVE_UNIFORMS)) { index ->
            val uniform = GL33.glGetActiveUniform(program, index, maxLength, size, type)
            if (!isSampler(type[0])) return@repeat
            for (element in 0 until size[0]) {
                val name = samplerElement(uniform, element)
                val location = GL33.glGetUniformLocation(program, name)
                if (location >= 0 && location != transforms) add(GL33.glGetUniformi(program, location))
            }
        }
    }
}

internal fun samplerElement(uniform: String, element: Int): String {
    if (element == 0) return uniform
    val array = uniform.lastIndexOf("[0]")
    return if (array < 0) "$uniform[$element]" else uniform.replaceRange(array, array + 3, "[$element]")
}

private fun isSampler(type: Int) = when (type) {
    GL33.GL_SAMPLER_1D, GL33.GL_SAMPLER_2D, GL33.GL_SAMPLER_3D, GL33.GL_SAMPLER_CUBE,
    GL33.GL_SAMPLER_1D_ARRAY, GL33.GL_SAMPLER_2D_ARRAY, GL33.GL_SAMPLER_2D_RECT, GL33.GL_SAMPLER_BUFFER,
    GL33.GL_SAMPLER_2D_MULTISAMPLE, GL33.GL_SAMPLER_2D_MULTISAMPLE_ARRAY, GL40.GL_SAMPLER_CUBE_MAP_ARRAY,
    GL33.GL_SAMPLER_1D_SHADOW, GL33.GL_SAMPLER_2D_SHADOW, GL33.GL_SAMPLER_CUBE_SHADOW,
    GL33.GL_SAMPLER_1D_ARRAY_SHADOW, GL33.GL_SAMPLER_2D_ARRAY_SHADOW, GL33.GL_SAMPLER_2D_RECT_SHADOW,
    GL40.GL_SAMPLER_CUBE_MAP_ARRAY_SHADOW,
    GL33.GL_INT_SAMPLER_1D, GL33.GL_INT_SAMPLER_2D, GL33.GL_INT_SAMPLER_3D, GL33.GL_INT_SAMPLER_CUBE,
    GL33.GL_INT_SAMPLER_1D_ARRAY, GL33.GL_INT_SAMPLER_2D_ARRAY, GL33.GL_INT_SAMPLER_2D_RECT, GL33.GL_INT_SAMPLER_BUFFER,
    GL33.GL_INT_SAMPLER_2D_MULTISAMPLE, GL33.GL_INT_SAMPLER_2D_MULTISAMPLE_ARRAY, GL40.GL_INT_SAMPLER_CUBE_MAP_ARRAY,
    GL33.GL_UNSIGNED_INT_SAMPLER_1D, GL33.GL_UNSIGNED_INT_SAMPLER_2D, GL33.GL_UNSIGNED_INT_SAMPLER_3D,
    GL33.GL_UNSIGNED_INT_SAMPLER_CUBE, GL33.GL_UNSIGNED_INT_SAMPLER_1D_ARRAY, GL33.GL_UNSIGNED_INT_SAMPLER_2D_ARRAY,
    GL33.GL_UNSIGNED_INT_SAMPLER_2D_RECT, GL33.GL_UNSIGNED_INT_SAMPLER_BUFFER, GL33.GL_UNSIGNED_INT_SAMPLER_2D_MULTISAMPLE,
    GL33.GL_UNSIGNED_INT_SAMPLER_2D_MULTISAMPLE_ARRAY, GL40.GL_UNSIGNED_INT_SAMPLER_CUBE_MAP_ARRAY -> true
    else -> false
}
