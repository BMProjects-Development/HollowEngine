package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import org.lwjgl.opengl.GL33.*
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import kotlin.test.*

class ShaderResourcesTest {
    @Test
    fun `cluster indices need unsigned buffer samplers distinct from floating point lights`() {
        val key = StageKey("lighting", ShaderStage.FRAGMENT)
        val patch = shaderPatch("lights") {
            val lights = samplerBuffer("lights", 3)
            val cells = samplerBuffer("cells", 2, BufferSampleType.UINT)
            program(key.program, key.stage) { declare(lights, cells) }
        }
        val sources = ShaderSources(mapOf(key to "#version 150\nvoid main() {}"))
        val plan = ShaderPatchPlanner(listOf(patch)).plan(ShaderBackend.VANILLA, sources)
        val inputs = plan.resourcesByProgram.getValue(key.program).filterIsInstance<ShaderInput>()
        fun link(indexType: Int) = ShaderBindings.validate(
            1, inputs, mapOf("lights" to ProgramInput(1, GL_SAMPLER_BUFFER, 1),
                "cells" to ProgramInput(2, indexType, 1)), emptyMap(), 4, setOf(0, 2), 3,
        )
        val bindings = link(GL_UNSIGNED_INT_SAMPLER_BUFFER)
        assertEquals(1, bindings.textureUnit("lights"))
        assertEquals(3, bindings.textureUnit("cells"))
        assertFailsWith<IllegalArgumentException> { link(GL_SAMPLER_BUFFER) }
        assertFailsWith<IllegalArgumentException> { link(GL_INT_SAMPLER_BUFFER) }
    }

    @Test
    fun `a folded camera expression does not disable shared or per-draw uniforms`() {
        val writes = mutableListOf<String>()
        val material = MaterialBindings().apply {
            expression { sharedUniform<Float>("basis") { fail("Folded input was written") } }
            sharedUniform<Float>("frame") { writes += "frame:$it" }
            uniform<Float>("surface") { location, draw -> writes += "${draw.name}:$location" }
        }
        val key = StageKey("model", ShaderStage.FRAGMENT)
        val patch = shaderPatch("material") {
            val inputs = material.register(this)
            program("model", ShaderStage.FRAGMENT) { declare(*inputs.toTypedArray()) }
        }
        val source = ShaderSources(mapOf(key to "#version 150\nvoid main() {}"))
        val inputs = ShaderPatchPlanner(listOf(patch)).plan(ShaderBackend.VANILLA, source).resources.filterIsInstance<ShaderInput>()
        val active = mapOf("frame" to ProgramInput(7, GL_FLOAT, 1), "surface" to ProgramInput(9, GL_FLOAT, 1))
        val required = inputs - material.inactiveInputs(active.keys)
        val writer = material.link(ShaderBindings.validate(1, required, active, emptyMap(), 0, emptySet(), 0))
        writer.scoped {
            writer.write(PbrMaterial(name = "skin"))
            writer.write(PbrMaterial(name = "coat"))
        }
        writer.scoped { writer.write(PbrMaterial(name = "armor")) }
        assertEquals(listOf("frame:7", "skin:9", "coat:9", "frame:7", "armor:9"), writes)
    }

    @Test
    fun `a folded scene lookup frees all its slots but partial bindings fail`() {
        val material = MaterialBindings().apply {
            sampler("albedo", "Albedo")
            expression {
                sharedTexture("sun") { 4 }
                sharedTexture("moon") { 5 }
            }
            scene({ true }) {
                sharedTexture("scene") { 2 }
                sharedTexture("depth") { 3 }
            }
        }
        val key = StageKey("model", ShaderStage.FRAGMENT)
        val patch = shaderPatch("material") {
            val inputs = material.register(this)
            program("model", ShaderStage.FRAGMENT) { declare(*inputs.toTypedArray()) }
        }
        val raw = ShaderSources(mapOf(key to "#version 150\nvoid main() {}"))
        val plan = ShaderPatchPlanner(listOf(patch)).plan(ShaderBackend.VANILLA, raw)
        assertTrue(plan.rejected.isEmpty(), plan.rejected.toString())
        val inputs = plan.resources.filterIsInstance<ShaderInput>()
        fun bind(vararg active: String): MaterialWriter {
            val uniforms = active.mapIndexed { i, name -> name to ProgramInput(i, GL_SAMPLER_2D, 1) }.toMap()
            val linked = inputs - material.inactiveInputs(uniforms.keys)
            return material.link(ShaderBindings.validate(1, linked, uniforms, emptyMap(), active.size, emptySet(), 0))
        }
        assertNull(bind("albedo").readsScene)
        assertNull(bind("albedo", "sun", "moon").readsScene)
        assertFailsWith<IllegalArgumentException> { bind("albedo", "moon") }
        assertNotNull(bind("albedo", "scene", "depth").readsScene)
        assertFailsWith<IllegalArgumentException> { bind("albedo", "scene") }
        assertFailsWith<IllegalArgumentException> { bind("scene", "depth") }
    }

    @Test
    fun `model maps and instance buffer share the lowest free units even on large drivers`() {
        val maps = (1..7).map { TextureSampler("map$it") }
        val transforms = BufferSampler("transforms", minimumTexels = 11)
        val inputs = maps + transforms
        val uniforms = inputs.mapIndexed { i, input -> input.name to ProgramInput(i + 10, input.glType, 1) }.toMap()
        val host = modelSamplers(listOf("Sampler1", "Sampler2"), listOf(4, 5))
        fun resolve(capacity: Int) =
            ShaderBindings.validate(1, inputs, uniforms, emptyMap(), capacity, host.occupiedUnits(), 11)

        for (capacity in listOf(11, 64, 192)) {
            val layout = resolve(capacity)
            assertEquals((3..10).toList(), inputs.map(layout::textureUnit))
        }
        assertFailsWith<IllegalArgumentException> { resolve(10) }
    }

    @Test
    fun `allocation skips deferred assignments and fills gaps without imposing an artificial cap`() {
        val a = TextureSampler("a")
        val b = TextureSampler("b")
        val uniforms = mapOf("a" to ProgramInput(1, GL_SAMPLER_2D, 1), "b" to ProgramInput(2, GL_SAMPLER_2D, 1))
        val host = HostSamplers(reserved = setOf(0, 1, 2), assignments = mapOf(20 to 3, 21 to 5))
        val occupied = host.occupiedUnits()
        occupied += 6 // Active sampler outside the host descriptor.
        val bindings = ShaderBindings.validate(1, listOf(a, a, b), uniforms, emptyMap(), 192, occupied, 0)
        assertEquals(4, bindings.textureUnit(a))
        assertEquals(7, bindings.textureUnit(b))

        val crowded = ShaderBindings.validate(1, listOf(a, b), uniforms, emptyMap(), 192, (0..189).toSet(), 0)
        assertEquals(190, crowded.textureUnit(a))
        assertEquals(191, crowded.textureUnit(b))
    }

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
