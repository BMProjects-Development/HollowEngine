package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import org.lwjgl.opengl.GL33.*
import kotlin.test.*

class ShaderResourcesTest {
    @Test
    fun `a variant reserves distinct free units and rejects missing or incompatible inputs before drawing`() {
        val key = StageKey("model", ShaderStage.VERTEX)
        val patch = shaderPatch("instances") {
            val transforms = samplerBuffer("transforms", minimumTexels = 11)
            val colors = samplerBuffer("colors")
            val count = uniform<Int>("count")
            val slot = attribute<Float>("slot")
            program(key.program, key.stage) { declare(transforms, colors, count, slot) }
        }
        val sources = ShaderSources(mapOf(key to "#version 150\nvoid main() { gl_Position = vec4(0.0); }"))
        val plan = ShaderPatchPlanner(listOf(patch)).plan(ShaderBackend.VANILLA, sources)
        val inputs = plan.resourcesByProgram.getValue(key.program).filterIsInstance<ShaderInput>()
        val uniforms = mapOf(
            "transforms" to ProgramInput(1, GL_SAMPLER_BUFFER, 1),
            "colors" to ProgramInput(2, GL_SAMPLER_BUFFER, 1),
            "count" to ProgramInput(3, GL_INT, 1),
        )
        val attributes = mapOf("slot" to ProgramInput(0, GL_FLOAT, 1))
        fun resolve(
            active: Map<String, ProgramInput> = uniforms,
            layout: Map<String, ProgramInput> = attributes,
            capacity: Int = 4,
            texels: Int = 11,
        ) = ShaderBindings.validate(1, inputs, active, layout, capacity, setOf(0, 3), texels)

        val linked = resolve()
        assertEquals(setOf(1, 2), setOf(linked.textureUnit("transforms"), linked.textureUnit("colors")))
        assertEquals(0, linked.attributeLocation("slot"))
        assertFailsWith<IllegalArgumentException> { resolve(uniforms - "count") }
        assertFailsWith<IllegalArgumentException> { resolve(uniforms + ("count" to ProgramInput(3, GL_FLOAT, 1))) }
        assertFailsWith<IllegalArgumentException> { resolve(layout = emptyMap()) }
        assertFailsWith<IllegalArgumentException> { resolve(capacity = 2) }
        assertFailsWith<IllegalArgumentException> { resolve(texels = 10) }
    }
}
