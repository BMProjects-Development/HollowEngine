package ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr

import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.common.config.ScreenReflectionQuality
import ru.hollowhorizon.hollowengine.common.models.MaterialBlend
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import kotlin.test.*

class ReflectionRequestTest {
    private val graph = ShaderNodeLibrary.defaultPbr()

    private fun ShaderGraph.request(quality: () -> ScreenReflectionQuality = { ScreenReflectionQuality.MEDIUM }) = ShaderGraphCompiler.compile(this).also {
        assertTrue(it.diagnostics.isEmpty(), it.diagnostics.toString())
    }.reflectionRequest(quality)

    @Test
    fun `the current quality controls snapshot requests without rebuilding a program`() {
        var quality = ScreenReflectionQuality.LOW
        val readsScene = assertNotNull(graph.request { quality })
        val brushed = surface(0.55f)
        assertFalse(readsScene(brushed))
        quality = ScreenReflectionQuality.MEDIUM
        assertTrue(readsScene(brushed))
        quality = ScreenReflectionQuality.OFF
        assertFalse(readsScene(surface(0f)))
    }

    private fun surface(roughness: Float, maps: Map<String, TextureSource> = emptyMap()) = PbrMaterial(
        surface = MaterialSpec(arguments = mapOf(ModelProperties.ROUGHNESS to roughness), textures = maps),
    )

    @Test
    fun `a smooth surface requests a snapshot only in the opaque queue`() {
        val readsScene = assertNotNull(graph.request())
        val mirror = surface(0f)
        assertTrue(readsScene(mirror))
        assertFalse(readsScene(mirror.copy(blend = MaterialBlend.BLEND)))
        assertFalse(readsScene(surface(1f)))
        assertTrue(readsScene(surface(1f, mapOf(ModelProperties.METALLIC_ROUGHNESS_MAP to TextureSource.Asset("test:mr.png")))))
    }

    @Test
    fun `a constant node and a per-instance coat control the copy without reading GLSL`() {
        val matte = graph.withNode(ShaderGraphNode("constant", "hollowengine:input/float", values = mapOf("Value" to listOf(1f))))
            .withLink("constant", "Out", "pbr", "Roughness")
        assertNull(matte.request())
        val coated = matte.withProperty(ShaderGraphProperty("Varnish", default = listOf(0f)))
            .withNode(ShaderGraphNode("weight", ShaderNodeLibrary.PROPERTY, options = mapOf("property" to "Varnish")))
            .withLink("weight", "Out", "pbr", "Coat")
        val request = assertNotNull(coated.request())
        assertFalse(request(surface(0f)))
        assertTrue(request(PbrMaterial(surface = MaterialSpec(arguments = mapOf("Varnish" to 0.6f)))))
    }

    @Test
    fun `a matte base can have a glossy coat or a procedural roughness`() {
        val matte = graph.withValue("pbr", "Roughness", listOf(1f))
        assertNull(matte.request())
        assertNull(graph.withValue("pbr", "Occlusion", listOf(0f)).request())
        val coat = matte.withValue("pbr", "Coat", listOf(0.7f))
        assertTrue(assertNotNull(coat.request())(surface(1f)))
        val animated = graph.withNode(ShaderGraphNode("clock", "hollowengine:input/time"))
            .withLink("clock", "Time", "pbr", "Roughness")
        assertTrue(assertNotNull(animated.request())(surface(1f)))
    }
}
