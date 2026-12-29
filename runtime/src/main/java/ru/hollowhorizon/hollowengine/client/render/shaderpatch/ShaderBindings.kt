package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import org.lwjgl.opengl.GL33.*
import org.lwjgl.system.MemoryStack
import ru.hollowhorizon.hollowengine.bridge.client.ShaderBindingHolder

/** Unwind scoped state on rebind and on failed setup, even if the host never reaches clear(). */
internal fun combineShaderUpdates(updates: List<Runnable>): Runnable? {
    if (updates.isEmpty()) return null
    if (updates.none { it is ShaderBindingHolder.Scoped }) {
        return updates.singleOrNull() ?: Runnable { for (index in updates.indices) updates[index].run() }
    }
    return object : ShaderBindingHolder.Scoped {
        private var bound = 0

        override fun run() {
            release()
            try {
                while (bound < updates.size) updates[bound++].run()
            } catch (failure: Throwable) {
                release()
                throw failure
            }
        }

        override fun release() {
            while (bound > 0) (updates[--bound] as? ShaderBindingHolder.Scoped)?.release()
        }
    }
}

internal fun requireLinkedProgram(program: Int) {
    check(glGetProgrami(program, GL_LINK_STATUS) == GL_TRUE) {
        "Could not link shader program $program: ${glGetProgramInfoLog(program)}"
    }
}

internal data class ProgramInput(val location: Int, val type: Int, val count: Int)

/** The host may defer its sampler assignments until apply(), when GL still reports zero at link time. */
internal class HostSamplers(
    val reserved: Set<Int> = emptySet(),
    val assignments: Map<Int, Int> = emptyMap(),
    val afterApply: Runnable? = null,
) {
    fun occupiedUnits(): MutableSet<Int> = reserved.toMutableSet().apply { addAll(assignments.values) }

    companion object {
        fun sequential(locations: List<Int>) = HostSamplers(
            assignments = locations.withIndex().associate { it.value to it.index },
        )
    }
}

/** All driver queries and allocation take place before the host publishes a program. */
class ShaderBindings private constructor(
    val program: Int,
    private val uniforms: Map<String, ProgramInput>,
    private val attributes: Map<String, ProgramInput>,
    private val units: Map<String, Int>,
    val maxBufferTexels: Int,
    private val hostUpdate: Runnable?,
) {
    operator fun get(input: ShaderInput): Int =
        (if (input.attribute) attributes else uniforms).getValue(input.name).location

    fun attributeLocation(name: String) = attributes[name]?.location ?: -1
    internal val activeUniforms get() = uniforms.keys
    fun attributeLocation(name: String, alias: String) = attributes[name]?.location ?: attributeLocation(alias)
    fun uniformLocation(name: String) = uniforms.getValue(name).location
    fun textureUnit(sampler: ShaderSampler) = textureUnit(sampler.name)
    fun textureUnit(name: String) = units.getValue(name)

    internal fun updates(resources: Collection<ShaderResource>): Runnable? {
        val updates = mutableListOf<Runnable>()
        hostUpdate?.let(updates::add)
        for ((name, unit) in units) {
            val location = uniformLocation(name)
            updates += Runnable { glUniform1i(location, unit) }
        }
        for (resource in resources) {
            if (resource is ShaderBinder) resource.link(this)?.let(updates::add)
        }
        return combineShaderUpdates(updates)
    }

    companion object {
        internal fun resolve(
            program: Int, resources: Collection<ShaderResource>, host: HostSamplers = HostSamplers(),
            vertexLayout: Boolean = false,
        ): ShaderBindings {
            val inputs = resources.filterIsInstance<ShaderInput>()
            val samplers = inputs.filterIsInstance<ShaderSampler>().mapTo(linkedSetOf(), ShaderInput::name)
            val reserved = host.occupiedUnits()
            val uniforms = linkedMapOf<String, ProgramInput>()
            val attributes = linkedMapOf<String, ProgramInput>()
            MemoryStack.stackPush().use { stack ->
                val size = stack.mallocInt(1)
                val type = stack.mallocInt(1)
                if (inputs.any { !it.attribute }) {
                    val length = glGetProgrami(program, GL_ACTIVE_UNIFORM_MAX_LENGTH)
                    repeat(glGetProgrami(program, GL_ACTIVE_UNIFORMS)) { index ->
                        val raw = glGetActiveUniform(program, index, length, size, type)
                        val name = raw.removeSuffix("[0]")
                        val location = glGetUniformLocation(program, raw)
                        if (location >= 0) uniforms[name] = ProgramInput(location, type[0], size[0])
                        if (name in samplers) {
                            require(location !in host.assignments) { "Sampler $name is already assigned by the host" }
                        } else if (samplers.isNotEmpty() && isSampler(type[0])) {
                            for (i in 0 until size[0]) {
                                val slot = if (i == 0) location else glGetUniformLocation(program, samplerElement(raw, i))
                                if (slot >= 0 && slot !in host.assignments) reserved.add(glGetUniformi(program, slot))
                            }
                        }
                    }
                }
                if (vertexLayout || inputs.any { it.attribute }) {
                    val length = glGetProgrami(program, GL_ACTIVE_ATTRIBUTE_MAX_LENGTH)
                    repeat(glGetProgrami(program, GL_ACTIVE_ATTRIBUTES)) { index ->
                        val name = glGetActiveAttrib(program, index, length, size, type)
                        val location = glGetAttribLocation(program, name)
                        if (location >= 0) attributes[name] = ProgramInput(location, type[0], size[0])
                    }
                }
            }
            val capacity = if (samplers.isEmpty()) 0 else glGetInteger(GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS)
            val maxBufferTexels = if (samplers.isEmpty()) 0 else glGetInteger(GL_MAX_TEXTURE_BUFFER_SIZE)
            val inactive = resources.filterIsInstance<MaterialBindings>().singleOrNull()?.inactiveInputs(uniforms.keys).orEmpty()
            return validate(program, inputs - inactive, uniforms, attributes, capacity, reserved, maxBufferTexels, host.afterApply)
        }

        internal fun validate(
            program: Int, inputs: List<ShaderInput>, uniforms: Map<String, ProgramInput>, attributes: Map<String, ProgramInput>,
            capacity: Int, reserved: Set<Int>, maxBufferTexels: Int, hostUpdate: Runnable? = null,
        ): ShaderBindings {
            val units = linkedMapOf<String, Int>()
            var unit = 0
            for (input in inputs) {
                val slot = (if (input.attribute) attributes else uniforms)[input.name]
                require(slot != null && slot.location >= 0) { "Missing required shader input $input" }
                require(slot.type == input.glType && slot.count == input.count) {
                    "Expected ${input.type} $input[${input.count}], got GL type ${slot.type}[${slot.count}]"
                }
                if (input is BufferSampler) {
                    require(maxBufferTexels >= input.minimumTexels) {
                        "$input requires ${input.minimumTexels} buffer texels, only $maxBufferTexels available"
                    }
                }
                if (input is ShaderSampler && input.name !in units) {
                    while (unit < capacity && unit in reserved) unit++
                    require(unit < capacity) { "No texture unit available for $input" }
                    units[input.name] = unit++
                }
            }
            return ShaderBindings(program, uniforms, attributes, units, maxBufferTexels, hostUpdate)
        }
    }
}
