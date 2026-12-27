package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import org.joml.Matrix4f
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderPreviewMesh
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

class ShaderGraphPreviewTest {
    @Test
    fun `the default preview texel preserves material color and coverage at every UV`() {
        val texture = ShaderNodeLibrary.defaultPbr().preview.texture
        val path = "/assets/" + texture.replace(':', '/')
        val image = checkNotNull(javaClass.getResourceAsStream(path)).use { ImageIO.read(it) }
        val pixels = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
        assertTrue(pixels.all { it == -1 }, "$texture tints or masks the preview")
    }

    @Test
    fun `the rotating preview cube stays inside the frame at every corner`() {
        val sides = listOf(-1f, 1f)
        for (frame in 0..120) {
            val camera = ShaderPreviewCamera(ShaderPreviewMesh.CUBE, frame / 10f, rotate = true)
            val clip = Matrix4f(camera.projection).mul(camera.view).mul(camera.model)
            for (x in sides) for (y in sides) for (z in sides) {
                val p = clip.transformProject(Vector3f(x, y, z))
                assertTrue(abs(p.x) < 1f && abs(p.y) < 1f && abs(p.z) < 1f, "Clipped corner at $p")
            }
        }
    }
}
