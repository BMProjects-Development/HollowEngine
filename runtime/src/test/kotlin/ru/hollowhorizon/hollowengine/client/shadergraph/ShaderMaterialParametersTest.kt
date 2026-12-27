package ru.hollowhorizon.hollowengine.client.shadergraph

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr.normalScale
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import kotlin.test.*

class ShaderMaterialParametersTest {
    private fun ShaderGraph.parameters(): List<String> = modelParameters(ShaderGraphCompiler.compile(this), null)
        .map { it.name }

    @Test
    fun `overriding model channels drops only their own inputs and keeps shared samplers`() {
        val source = ShaderNodeLibrary.defaultPbr()
        val replaced = source.withValue("pbr", "Normal", listOf(0f, 0f, 1f))
            .withValue("pbr", "Metallic", listOf(1f))
        val keys = replaced.parameters()
        assertEquals(1, source.parameters().count { it == ModelProperties.METALLIC_ROUGHNESS_MAP })
        assertTrue(ModelProperties.NORMAL_MAP in source.parameters())
        assertFalse(ModelProperties.NORMAL_MAP in keys)
        assertFalse(ModelProperties.NORMAL_SCALE in keys)
        assertFalse(ModelProperties.METALLIC in keys)
        assertTrue(ModelProperties.ROUGHNESS in keys)
        assertTrue(ModelProperties.METALLIC_ROUGHNESS_MAP in keys)
        val custom = replaced.withValue("pbr", "Roughness", listOf(0.1f))
        assertFalse(ModelProperties.METALLIC_ROUGHNESS_MAP in custom.parameters())
    }

    @Test
    fun `unlit materials expose their actual channels and author properties only`() {
        val base = ShaderNodeLibrary.defaultSurface()
        assertEquals(setOf(ModelProperties.ALBEDO, ModelProperties.TINT), base.parameters().toSet())
        val graph = base.withProperty(ShaderGraphProperty("Effect", default = listOf(0.8f)))
        assertTrue("Effect" in graph.parameters())
        assertFalse(ModelProperties.ENVIRONMENT_MAP in graph.parameters())
    }

    @Test
    fun `editor hints round trip without invalidating the linked program`() {
        val value = ShaderGraphProperty("Strength", default = listOf(0.25f))
        val hints = value.copy(group = "Weather", description = "Rain intensity", min = 0f, max = 1f, step = 0.1f)
        val original = ShaderNodeLibrary.defaultSurface().withProperty(value)
        val edited = original.withPropertyChanged(value.name, hints)
        assertEquals(hints, ShaderGraphFormat.read(ShaderGraphFormat.write(edited)).property(value.name))
        assertTrue(edited.sameProgram(original))
        assertFalse(edited.withProperty(hints.copy(default = listOf(0.5f))).sameProgram(original))
        assertFailsWith<IllegalArgumentException> { hints.copy(min = 1f) }
        assertFailsWith<IllegalArgumentException> { hints.copy(step = -1f) }
    }

    @Test
    fun `placeholder normal cannot perturb a flat face even if its scale is set`() {
        val strength = MaterialSpec(arguments = mapOf(ModelProperties.NORMAL_SCALE to 2f))
        assertEquals(0f, PbrMaterial(surface = strength).normalScale())
        val texture = ResourceLocation.parse("test:normal.png")
        assertEquals(2f, PbrMaterial(surface = strength, normalTexture = texture).normalScale())
    }
}
