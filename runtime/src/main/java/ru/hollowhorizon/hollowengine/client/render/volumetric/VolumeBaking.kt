package ru.hollowhorizon.hollowengine.client.render.volumetric

import org.joml.Matrix4f
import org.joml.Vector3f
import org.joml.Vector3fc
import org.joml.Vector4f
import org.lwjgl.opengl.GL42.*
import org.lwjgl.opengl.GL43.glDispatchCompute
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.render.FrameStorage
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.MaterialBindings
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderBindings
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.shaderSource
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.common.config.VolumeQuality
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import kotlin.math.*

internal fun volumeFilters(mips: Boolean) {
    glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MIN_FILTER, if (mips) GL_LINEAR_MIPMAP_LINEAR else GL_LINEAR)
    glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
    for (axis in arrayOf(GL_TEXTURE_WRAP_S, GL_TEXTURE_WRAP_T, GL_TEXTURE_WRAP_R)) {
        glTexParameteri(GL_TEXTURE_3D, axis, GL_CLAMP_TO_EDGE)
    }
}

internal data class BakeSize(val x: Int, val y: Int, val z: Int) {
    val lastLevel = maxOf(x, y, z).countTrailingZeroBits()
    val bytes = (0..lastLevel).sumOf { level ->
        max(1, x shr level) * max(1, y shr level) * max(1, z shr level) * 16L
    } + x * y * z / 2L

    /** Estimate graph work from projected column count and the maximum ray length. */
    fun worthRefreshing(bounds: FroxelBounds, shadow: Boolean, resident: Boolean = false): Boolean {
        val columns = (bounds.right - bounds.left).toLong() * (bounds.top - bounds.bottom)
        val probes = columns * max(1f, (bounds.far - bounds.near) / 0.32f)
        val evaluations = if (shadow) probes * 4 else probes
        // Keep a resident field through small changes in projected size at the crossover.
        return evaluations >= x * y * z * (if (resident) 0.8f else 1f)
    }

    companion object {
        fun fit(scale: Vector3fc, quality: VolumeQuality): BakeSize {
            val limit = Integer.highestOneBit(quality.fieldSize)
            val longest = maxOf(scale.x(), scale.y(), scale.z()).coerceAtLeast(1e-6f)
            fun axis(length: Float): Int {
                val target = min(length * 8f, length / longest * limit)
                return Integer.highestOneBit(max(4, target.roundToInt() - 1)) * 2
            }
            return BakeSize(axis(scale.x()), axis(scale.y()), axis(scale.z()))
        }
    }
}

internal fun ShaderGraphCode.localVolume(): Boolean =
    properties.none { it.type == ShaderType.TEXTURE } && inputs.all {
        when (it) {
            ShaderInput.GENERATED, ShaderInput.GENERATED_STEP, ShaderInput.OBJECT_POSITION, ShaderInput.TIME,
            ShaderInput.BOUNDARY_DISTANCE, ShaderInput.SURFACE_DISTANCE, ShaderInput.UV, ShaderInput.COLOR -> true
            else -> false
        }
    }

internal class VolumeBakeProgram(code: ShaderGraphCode, val shadow: Boolean) : AutoCloseable {
    private val bindings = MaterialBindings().apply { properties(code) }
    private val inputs = bindings.standaloneInputs()
    val animated = ShaderInput.TIME in code.inputs
    private val pass = VolumeProgram(buildString {
        appendLine("#version 330 core")
        for (input in inputs) appendLine("uniform ${input.type} ${input.name};")
        for (shape in VolumeShape.entries) appendLine("#define HE_${shape.name} ${shape.ordinal}")
        appendLine(shaderSource("volumetric/shape.glsl"))
        appendLine(code.volumeFunction())
        appendLine(shaderSource("volumetric/bake.glsl"))
    })
    private val writer = try {
        bindings.link(ShaderBindings.resolve(pass.id, inputs + bindings))
    } catch (e: Exception) {
        pass.close()
        throw e
    }

    fun draw(part: VolumePart, size: BakeSize) {
        pass.use()
        val scale = part.scale
        glUniform3f(pass["he_GridSize"], size.x.toFloat(), size.y.toFloat(), size.z.toFloat())
        glUniform3f(pass["he_AxisScale"], scale.x, scale.y, scale.z)
        glUniform1i(pass["he_Shape"], part.shape.ordinal)
        pass.matrix("he_Local", Matrix4f().scaling(1f / scale.x, 1f / scale.y, 1f / scale.z))
        pass.vector("he_Start", part.startColor)
        pass.vector("he_Parameters", part.parameters)
        writer.scoped {
            writer.write(part.material)
            pass.layers(size, 1)
        }
    }

    override fun close() = pass.close()
}

internal fun VolumeProgram.layers(size: BakeSize, divisor: Int) {
    glViewport(0, 0, max(1, size.x / divisor), max(1, size.y / divisor))
    glUniform1i(get("he_First"), 0)
    glUniform3i(get("he_Crop"), 0, 0, 0)
    glDrawArraysInstanced(GL_TRIANGLES, 0, 3, max(1, size.z / divisor))
}

internal class BakedVolume(val size: BakeSize) : AutoCloseable {
    val scattering = texture(GL_RGBA16F, 1)
    val radiance = texture(GL_RGBA16F, 1)
    val lighting = texture(GL_RG16F, 2)
    var generation = 0L
    var shadow = false
        private set
    private var time: Float? = null
    private var sun: Vector3f? = null

    private fun texture(format: Int, divisor: Int): Int {
        val id = glGenTextures()
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_3D, id)
        val last = if (divisor == 1) size.lastLevel else 0
        for (level in 0..last) {
            glTexImage3D(GL_TEXTURE_3D, level, format, max(1, (size.x / divisor) shr level),
                max(1, (size.y / divisor) shr level), max(1, (size.z / divisor) shr level), 0, GL_RGBA, GL_FLOAT, 0L)
        }
        volumeFilters(divisor == 1)
        return id
    }

    private fun target(color: Int, second: Int, level: Int = 0) {
        glFramebufferTexture(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, color, level)
        glFramebufferTexture(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT1, second, level)
        if (second != 0) glDrawBuffers(intArrayOf(GL_COLOR_ATTACHMENT0, GL_COLOR_ATTACHMENT1))
        else glDrawBuffer(GL_COLOR_ATTACHMENT0)
        check(glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE) { "Incomplete volume bake target" }
    }

    fun update(program: VolumeBakeProgram, part: VolumePart, direction: Vector3f, changed: Boolean) {
        val seconds = if (program.animated) part.material.clipTime ?: TickHandler.renderSeconds else null
        val refresh = changed || time != seconds
        val step = if (program.shadow) part.inverse.transformDirection(direction, Vector3f()) else Vector3f()
        if (!refresh && sun?.equals(step, 1e-5f) == true) return
        glDisable(GL_SCISSOR_TEST)
        glDisablei(GL_BLEND, 0)
        glDisablei(GL_BLEND, 1)
        glColorMaski(1, true, true, true, true)
        if (refresh) {
            target(scattering, radiance)
            program.draw(part, size)
        }
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_3D, scattering)
        glActiveTexture(GL_TEXTURE1)
        glBindTexture(GL_TEXTURE_3D, radiance)
        if (refresh) buildMips()
        target(lighting, 0)
        val light = VolumePrograms.builtin("bake_light") {
            VolumeProgram("#version 330 core\n" + shaderSource("volumetric/self_shadow.glsl") +
                "\n" + shaderSource("volumetric/bake_light.glsl"))
        }
        light.use()
        glUniform1i(light["he_Scattering"], 0)
        glUniform1i(light["he_Radiance"], 1)
        glUniform3f(light["he_SunDirection"], step.x, step.y, step.z)
        glUniform1f(light["he_TintAlpha"], if (program.shadow) part.startColor.w else 0f)
        light.layers(size, 2)
        shadow = program.shadow
        time = seconds
        sun = step
    }

    private fun buildMips() {
        val compute = if (VolumeStatistics.forceRasterIntegration) null else VolumePrograms.compute("bake_mip")
        val mip = compute ?: VolumePrograms.builtin("raster_mip") {
            VolumeProgram("#version 330 core\n" + shaderSource("volumetric/bake_mip.glsl"))
        }
        mip.use()
        glUniform1i(mip["he_Scattering"], 0)
        glUniform1i(mip["he_Radiance"], 1)
        if (compute != null) {
            withVolumeImage(0) {
                withVolumeImage(1) {
                    for (level in 1..size.lastLevel) {
                        fun groups(n: Int) = max(1, ((n shr level) + 3) / 4)
                        glBindImageTexture(0, scattering, level, true, 0, GL_WRITE_ONLY, GL_RGBA16F)
                        glBindImageTexture(1, radiance, level, true, 0, GL_WRITE_ONLY, GL_RGBA16F)
                        glUniform1i(mip["he_Level"], level - 1)
                        glDispatchCompute(groups(size.x), groups(size.y), groups(size.z))
                        glMemoryBarrier(GL_TEXTURE_FETCH_BARRIER_BIT or GL_SHADER_IMAGE_ACCESS_BARRIER_BIT)
                    }
                }
            }
            return
        }
        fun limit(level: Int) {
            for (unit in 0..1) {
                glActiveTexture(GL_TEXTURE0 + unit)
                glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MAX_LEVEL, level)
            }
        }
        try {
            for (level in 1..size.lastLevel) {
                limit(level - 1)
                target(scattering, radiance, level)
                glUniform1i(mip["he_Level"], level - 1)
                mip.layers(size, 1 shl level)
            }
        } finally {
            limit(size.lastLevel)
        }
    }

    override fun close() {
        glDeleteTextures(scattering)
        glDeleteTextures(radiance)
        glDeleteTextures(lighting)
    }
}

/** Per-view pool. An animated graph reuses its textures and updates once per distinct sample time. */
internal class VolumeBaking : AutoCloseable {
    private data class Content(
        val surface: MaterialSpec, val shape: VolumeShape, val scale: Vector3f,
        val tint: Vector4f, val size: BakeSize,
    )
    private data class Key(val content: Content, val orientation: Vector3f?, val clip: Float?)
    private class Request(val program: VolumeBakeProgram) {
        val parts = mutableListOf<VolumePart>()
        var previous: Key? = null
    }

    private val resident = mutableSetOf<Content>()

    private val storage = FrameStorage.Entry(::release)
    private val fields = linkedMapOf<Key, BakedVolume>()
    private var generation = 0L
    private var revision = -1L
    private var framebuffer = 0
    var bytes = 0L
        private set
    var count = 0
        private set

    fun prepare(parts: Collection<List<VolumePart>>, quality: VolumeQuality, direction: Vector3f) {
        if (revision != VolumePrograms.revision) {
            release()
            revision = VolumePrograms.revision
        }
        generation++
        count = 0
        if (!VolumeStatistics.baking) {
            resident.clear()
            return
        }
        val requests = linkedMapOf<Key, Request>()
        for (group in parts) for (part in group) {
            if (part.shell != 0f || part.shape !in supported || part.beam >= 0) continue
            val program = VolumePrograms.baker(part) ?: continue
            val scale = quantize(part.scale)
            val size = BakeSize.fit(scale, quality)
            val content = Content(part.material.surface, part.shape, scale, part.startColor, size)
            if (program.animated && !size.worthRefreshing(part.bounds, program.shadow, content in resident)) continue
            if (VolumePrograms.baked(program.shadow) == null) continue
            val key = Key(content,
                if (program.shadow) quantize(part.inverse.transformDirection(direction, Vector3f())) else null,
                if (program.animated) part.material.clipTime else null)
            requests.getOrPut(key) { Request(program) }.parts.add(part)
        }
        resident.clear()
        for ((key, request) in requests) {
            val field = fields[key] ?: continue
            request.previous = key
            field.generation = generation
        }
        for ((key, request) in requests) {
            if (request.previous != null) continue
            val previous = fields.entries.firstOrNull {
                it.value.generation != generation && it.key.content == key.content
            } ?: continue
            request.previous = previous.key
            previous.value.generation = generation
        }
        for ((key, request) in requests) {
            val size = key.content.size
            val previous = request.previous ?: fields.entries
                .firstOrNull { it.value.generation != generation && it.value.size == size }?.key
            val field = if (previous == null) allocate(size) ?: continue
                else fields.remove(previous)!!
            storage.touch()
            if (framebuffer == 0) framebuffer = glGenFramebuffers()
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer)
            try {
                field.update(request.program, request.parts.first(), direction, previous?.content != key.content)
            } catch (failure: Exception) {
                field.close()
                bytes -= size.bytes
                ShaderMaterials.warn(key.content.surface.graph, failure.message ?: "Cannot bake volume field")
                continue
            }
            fields[key] = field
            field.generation = generation
            resident.add(key.content)
            count++
            for (part in request.parts) part.baked = field
        }
    }

    private fun allocate(size: BakeSize): BakedVolume? {
        while (bytes + size.bytes > BYTE_BUDGET || fields.size >= MAX_FIELDS) {
            val oldest = fields.minByOrNull { it.value.generation } ?: return null
            if (oldest.value.generation == generation) return null
            val field = fields.remove(oldest.key)!!
            field.close()
            bytes -= field.size.bytes
        }
        return BakedVolume(size).also { bytes += size.bytes }
    }

    private fun quantize(v: Vector3f) = Vector3f(v).mul(4096f).round().div(4096f)

    private fun release() {
        resident.clear()
        fields.values.forEach(BakedVolume::close)
        fields.clear()
        if (framebuffer != 0) glDeleteFramebuffers(framebuffer)
        framebuffer = 0
        bytes = 0
    }

    override fun close() {
        storage.forget()
        release()
    }

    private companion object {
        const val MAX_FIELDS = 128
        const val BYTE_BUDGET = 32L * 1024 * 1024
        val supported = setOf(VolumeShape.BOX, VolumeShape.SPHERE, VolumeShape.CYLINDER)
    }
}
