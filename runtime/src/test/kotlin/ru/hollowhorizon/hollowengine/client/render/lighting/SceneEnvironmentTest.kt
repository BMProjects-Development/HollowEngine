package ru.hollowhorizon.hollowengine.client.render.lighting

import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Vector3d
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.client.render.WorldView
import ru.hollowhorizon.hollowengine.client.render.WorldViewContext
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import kotlin.test.*

class SceneEnvironmentTest {
    @Test
    fun `a nested studio preview restores the world environment even with no local lights`() {
        val camera = Matrix4f().translation(0.02f, -0.06f, 0f).rotateZ(0.01f).rotateY(0.5f)
        val projection = Matrix4f()
        val collector = SceneLightCollector(Vector3d(), camera, projection)
        val sky = SkyLight(Vec3(0.6, 0.7, 0.9), 0f, 1f, 0, 1f)
        WorldView(WorldViewContext()).use { view ->
            WorldViews.withView(view) {
                assertTrue(SceneLights.studio)
                for (environment in listOf(sky, null)) {
                    SceneLights.publish(collector, environment)
                    val world = SceneLights.revision
                    val buffers = assertNotNull(view.sceneLights).buffers
                    assertEquals(world, buffers.statistics.revision)
                    assertFalse(SceneLights.studio)
                    SceneLights.preview(null, null, Vector3f(), Matrix4f(), projection).use {
                        assertTrue(SceneLights.studio)
                        assertNull(SceneLights.sky)
                        assertNotEquals(world, SceneLights.revision)
                        assertNotSame(buffers, assertNotNull(view.sceneLights).buffers)
                    }
                    assertSame(environment, SceneLights.sky)
                    assertFalse(SceneLights.studio)
                    assertEquals(camera, SceneLights.viewMatrix)
                    assertEquals(world, SceneLights.revision)
                    assertSame(buffers, assertNotNull(view.sceneLights).buffers)
                }
            }
        }
    }
}
