package ru.hollowhorizon.hollowengine.client.shadergraph

import kotlin.test.*

class ShaderConditionsTest {
    private val phase = ShaderGraphProperty("Phase", default = listOf(0.5f))
    private val range = listOf(ShaderCondition("Phase"), ShaderCondition("Phase", ShaderComparison.LESS, 1f))
    private val tint = ShaderGraphProperty("Tint", ShaderType.VEC3, conditions = range)
    private val graph = ShaderGraph(properties = listOf(phase, tint))

    @Test
    fun `all conditions use the current value or the driver's default without modifying the property`() {
        assertTrue(graph.usage.active("Tint", emptyMap()))
        for (value in listOf(-1f, 0f, 1f, 2f)) {
            assertFalse(graph.usage.active("Tint", mapOf("Phase" to value)))
        }
        assertTrue(graph.usage.active("Tint", mapOf("Phase" to 0f), setOf("Phase")))
        assertTrue(graph.usage.active("Tint", mapOf("Phase" to Float.NaN)))
        assertTrue(graph.usage.active("Tint", mapOf("Phase" to 0.1f)))
    }

    @Test
    fun `renaming follows references and broken or circular rules leave inputs usable`() {
        val edited = graph.withPropertyChanged("Phase", phase.copy(name = "Weight"))
        val restored = ShaderGraphFormat.read(ShaderGraphFormat.write(edited))
        assertFalse(restored.usage.active("Tint", mapOf("Weight" to 1f)))
        val missing = restored.withoutProperty("Weight")
        assertTrue(missing.usage.invalid("Tint"))
        assertTrue(missing.usage.active("Tint", mapOf("Weight" to 1f)))
        assertFalse(graph.usage.canUse("Phase", "Tint"))
        val cyclic = ShaderConditions(listOf(
            phase.copy(conditions = listOf(ShaderCondition("Other"))),
            ShaderGraphProperty("Other", conditions = range),
        ))
        for (key in listOf("Phase", "Other")) {
            assertTrue(cyclic.invalid(key))
            assertTrue(cyclic.active(key, mapOf("Phase" to 0f, "Other" to 0f)))
        }
    }

    @Test
    fun `bundled transitions release the unused views at their endpoints`() {
        for (name in listOf("crossfade", "wipe", "radial", "noise", "distortion", "black")) {
            val file = requireNotNull(javaClass.getResource("/assets/hollowengine/materials/transitions/$name.material"))
            val material = ShaderGraphFormat.read(file.readText())
            fun inputs(progress: Float) = material.properties.filter {
                it.type == ShaderType.TEXTURE && material.usage.active(it.name, mapOf("Progress" to progress))
            }.map { it.name }
            assertEquals(listOf("ImageA"), inputs(0f), name)
            assertEquals(if (name == "black") emptyList() else listOf("ImageA", "ImageB"), inputs(0.5f), name)
            assertEquals(listOf("ImageB"), inputs(1f), name)
        }
    }
}
