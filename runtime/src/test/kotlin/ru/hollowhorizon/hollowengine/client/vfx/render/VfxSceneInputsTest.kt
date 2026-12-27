package ru.hollowhorizon.hollowengine.client.vfx.render

import com.google.gson.JsonParser
import org.lwjgl.opengl.GL33.GL_COLOR_BUFFER_BIT
import org.lwjgl.opengl.GL33.GL_DEPTH_BUFFER_BIT
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderInput
import kotlin.test.Test
import kotlin.test.assertEquals

class VfxSceneInputsTest {
    @Test
    fun surfaceCoordinatesAndSoftIntersectionsRequestDifferentAttachments() {
        val local = setOf(ShaderInput.POSITION, ShaderInput.VIEW_DIRECTION, ShaderInput.SCREEN_UV)
        assertEquals(0, surfaceSceneMask(local, 0f))
        assertEquals(GL_DEPTH_BUFFER_BIT, surfaceSceneMask(local, 0.1f))
        assertEquals(GL_DEPTH_BUFFER_BIT, surfaceSceneMask(local + ShaderInput.SCENE_DEPTH, 0f))
        val refractive = local + ShaderInput.SCENE_COLOR
        assertEquals(GL_COLOR_BUFFER_BIT, surfaceSceneMask(refractive, 0f))
        assertEquals(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT, surfaceSceneMask(refractive, 0.2f))
    }

    @Test
    fun graphSourceAndWorldColorShareOneCaptureWhileCoreTexturesStayIndependent() {
        assertEquals(GL_COLOR_BUFFER_BIT, sceneSamplerMask(listOf("Source"), graphSource = true))
        assertEquals(GL_COLOR_BUFFER_BIT, sceneSamplerMask(listOf("Source", "SceneColor"), graphSource = true))
        assertEquals(GL_DEPTH_BUFFER_BIT, sceneSamplerMask(listOf("Source", "SceneDepth")))
        val json = JsonParser.parseString(
            """{"samplers":[{"name":"Sampler0"},{"name":"Noise"},{"name":"SceneDepth"}]}"""
        ).asJsonObject
        val shader = VfxShaderDeclaration.parse(json)
        assertEquals(listOf("Noise"), shader.samplers)
        assertEquals(GL_DEPTH_BUFFER_BIT, shader.sceneMask)
    }
}
