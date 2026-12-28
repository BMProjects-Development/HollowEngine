package ru.hollowhorizon.hollowengine.client.vfx.render

import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraph
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraphProperty
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderType
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.vfx.VfxUniformValue
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.Test

class VfxGraphMaterialsTest {
    @Test
    fun baseEmissionOnlyRequestsBlurWhenItContributes() {
        val path = "test:effects/bsdf.material"
        fun emission(green: Float, strength: Float) = VfxUniformValues(
            path, arrayOf("Emission", "EmissionStrength"),
            floatArrayOf(0f, green, 0f, 1f, strength, 0f, 0f, 0f), emptyList(),
        )
        try {
            ShaderMaterials.changed(path, ShaderNodeLibrary.defaultPbr())
            assertFalse(VfxGraphMaterials.emits(path, null))
            assertFalse(VfxGraphMaterials.emits(path, emission(0f, 1f)))
            assertFalse(VfxGraphMaterials.emits(path, emission(1f, 0f)))
            assertTrue(VfxGraphMaterials.emits(path, emission(1f, 2f)))
            val material = MaterialSpec(graph = path, colors = mapOf("Tint" to Color.BLACK, "Emission" to Color.RED),
                arguments = mapOf("EmissionStrength" to 0.125f))
            assertTrue(VfxGraphMaterials.emits(path, material.effectUniforms()))
            val dark = material.copy(colors = mapOf("Tint" to Color.WHITE, "Emission" to Color.BLACK))
            assertFalse(VfxGraphMaterials.emits(path, dark.effectUniforms()))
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
