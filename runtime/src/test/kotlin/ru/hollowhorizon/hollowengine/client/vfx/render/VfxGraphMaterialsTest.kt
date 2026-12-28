package ru.hollowhorizon.hollowengine.client.vfx.render

import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraph
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary
import ru.hollowhorizon.hollowengine.common.vfx.VfxMaterialSpec
import kotlin.test.assertFalse
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraphProperty
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderType
import ru.hollowhorizon.hollowengine.common.vfx.VfxUniformValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VfxGraphMaterialsTest {
    @Test
    fun baseEmissionOnlyRequestsBlurWhenItContributes() {
        val path = "test:effects/bsdf.material"
        val material = VfxMaterialSpec(shader = path)
        fun emission(green: Float, strength: Float) = VfxUniformValues(
            path, arrayOf("Emission", "EmissionStrength"),
            floatArrayOf(0f, green, 0f, 1f, strength, 0f, 0f, 0f), emptyList(),
        )
        try {
            ShaderMaterials.changed(path, ShaderNodeLibrary.defaultPbr())
            assertFalse(material.needsGlow(null))
            assertFalse(material.needsGlow(emission(0f, 1f)))
            assertFalse(material.needsGlow(emission(1f, 0f)))
            assertTrue(material.needsGlow(emission(1f, 2f)))
            assertTrue(material.copy(glow = 1f).needsGlow(null))
        } finally {
            ShaderMaterials.changed(path, null)
        }
    }

    @Test
    fun `the properties of a material are what an effect gives values to, under their own names`() {
        val graph = ShaderGraph(
            properties = listOf(
                ShaderGraphProperty("Speed", ShaderType.FLOAT, listOf(2f)),
                ShaderGraphProperty("Tint", ShaderType.VEC4, listOf(1f, 0.5f, 0f, 1f)),
                ShaderGraphProperty("Noise", ShaderType.TEXTURE, texture = "hollowengine:textures/noise.png"),
            ),
        )
        val declaration = VfxGraphMaterials.declaration(graph)

        assertEquals(listOf("Speed", "Tint"), declaration.uniforms.map { it.name })
        assertTrue(declaration.uniform("Tint")!!.defaultValue() is VfxUniformValue.Color)
        assertEquals(listOf("Noise"), declaration.samplers)
        assertEquals("p_Speed", declaration.glslName("Speed"))
        assertEquals("hollowengine:textures/noise.png", declaration.samplerDefaults["Noise"])
        assertTrue(declaration.drawsGlow)
    }

    @Test
    fun `a material is told from a core shader by its extension`() {
        assertTrue(VfxGraphMaterials.isGraph("hollowengine:materials/energy_orb.material"))
        assertEquals(false, VfxGraphMaterials.isGraph("hollowengine:vfx/distortion"))
        assertEquals("hollowengine:materials/orb.material", VfxGraphMaterials.locationOf("assets/hollowengine/materials/orb.material"))
    }
}
