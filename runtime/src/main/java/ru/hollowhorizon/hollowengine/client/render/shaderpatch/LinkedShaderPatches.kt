package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import org.lwjgl.opengl.GL20.*
import org.lwjgl.opengl.GL30.glBindFragDataLocation
import org.lwjgl.system.MemoryStack
import ru.hollowhorizon.hollowengine.LOGGER
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.ShaderPreprocessor
import ru.hollowhorizon.hollowengine.bridge.client.LinkedShaderProgram

/**
 * Compile into an independent program before the host resolves its uniforms. Never detach stages
 * from a linked program. Capture tools may replay all its attachments together on a second link.
 */
internal object LinkedShaderPatches {
    private val stages = mapOf(ShaderStage.VERTEX to GL_VERTEX_SHADER, ShaderStage.FRAGMENT to GL_FRAGMENT_SHADER)

    internal var pipelineBindings: Set<ShaderResource>? = null
        private set

    fun <T> withPipelineBindings(resources: Set<ShaderResource>, build: () -> T): T {
        val previous = pipelineBindings
        pipelineBindings = resources
        return try {
            build()
        } finally {
            pipelineBindings = previous
        }
    }

    fun sources(name: String, program: Int): ShaderSources {
        val originals by lazy(LazyThreadSafetyMode.NONE) { attached(program) }
        return sources(name) { originals }
    }

    private fun sources(name: String, originals: () -> Map<Int, Int>): ShaderSources =
        ShaderSources.lazy(stages.keys.mapTo(linkedSetOf()) { StageKey(name, it) }) { key ->
            val shader = originals().getValue(stages.getValue(key.stage))
            ShaderPreprocessor.expand(glGetShaderSource(shader))
        }

    /** A successful replacement takes ownership of the original handle. On failure it remains intact. */
    fun patch(
        name: String,
        program: Int,
        backend: ShaderBackend = ShaderBackend.VANILLA,
        attributes: Map<String, Int> = emptyMap(),
        outputs: Map<String, Int> = emptyMap(),
        accepted: (ShaderPatchPlan) -> Unit = {},
    ): LinkedShaderProgram? {
        if (pipelineBindings != null) return null
        val originals by lazy(LazyThreadSafetyMode.NONE) { attached(program) }
        val plan = ShaderPatches.plan(backend, sources(name) { originals })
        if (plan.accepted.isEmpty()) return null

        var candidate = program
        try {
            if (plan.changes.isNotEmpty()) {
                candidate = glCreateProgram()
                check(candidate != 0) { "Could not create a replacement program" }
                for ((type, original) in originals) {
                    val stage = stages.entries.firstOrNull { it.value == type }?.key
                    val source = stage?.let { plan.changes[StageKey(name, it)] }
                    if (source == null) glAttachShader(candidate, original)
                    else compileStage(candidate, type, source)
                }
                attributes.forEach { (symbol, location) -> glBindAttribLocation(candidate, location, symbol) }
                outputs.forEach { (symbol, location) -> glBindFragDataLocation(candidate, location, symbol) }
                glLinkProgram(candidate)
                check(glGetProgrami(candidate, GL_LINK_STATUS) == GL_TRUE) { glGetProgramInfoLog(candidate) }
            }
            val result = LinkedShaderProgram(candidate, plan.resources.bindProgram(candidate))
            accepted(plan)
            if (candidate != program) glDeleteProgram(program)
            return result
        } catch (failure: Exception) {
            if (candidate != 0 && candidate != program) glDeleteProgram(candidate)
            LOGGER.warn("Could not activate {} on {}: {}", plan.applied, name, failure.message)
            return null
        }
    }

    private fun compileStage(program: Int, type: Int, source: String) {
        val shader = glCreateShader(type)
        check(shader != 0) { "Could not create shader stage $type" }
        try {
            glShaderSource(shader, source)
            glCompileShader(shader)
            check(glGetShaderi(shader, GL_COMPILE_STATUS) == GL_TRUE) { glGetShaderInfoLog(shader) }
            glAttachShader(program, shader)
        } finally {
            glDeleteShader(shader)
        }
    }

    private fun attached(program: Int): Map<Int, Int> = MemoryStack.stackPush().use { stack ->
        check(glGetProgrami(program, GL_LINK_STATUS) == GL_TRUE) { "Original program is not linked" }
        val ids = stack.mallocInt(glGetProgrami(program, GL_ATTACHED_SHADERS))
        glGetAttachedShaders(program, null, ids)
        buildMap {
            for (index in 0 until ids.limit()) {
                val id = ids[index]
                val type = glGetShaderi(id, GL_SHADER_TYPE)
                require(put(type, id) == null) { "Multiple shaders attached for the same stage" }
            }
        }
    }
}
