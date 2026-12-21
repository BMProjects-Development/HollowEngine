package ru.hollowhorizon.hollowengine.client.render

import org.joml.Matrix4f
import org.joml.Vector3d
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.deg
import kotlin.test.*

class WorldViewTest {
    @Test
    fun `contexts share a scene without duplicating submissions or taking ownership`() {
        val scene = Scene(SceneContext.CLIENT_DATA)
        val binding = WorldSceneBinding.of(scene)
        val a = WorldViewContext()
        val b = WorldViewContext()
        val first = binding.attach(a)
        binding.attach(b)
        assertFailsWith<IllegalStateException> { binding.attach(a) }
        assertSame(scene, a.snapshot().single().binding.scene)
        first.close()
        binding.attach(a)
        first.close()
        assertEquals(1, a.snapshot().size)
        a.close()
        assertTrue(a.snapshot().isEmpty())
        assertFalse(scene.isClosed)
        assertFailsWith<IllegalStateException> { binding.attach(a) }
        assertSame(binding, b.snapshot().single().binding)
        scene.close()
        assertTrue(b.snapshot().isEmpty())
        assertFailsWith<IllegalStateException> { binding.attach(b) }
    }

    @Test
    fun `failed inner view restores the caller and cannot drain its post passes`() {
        val context = WorldViewContext()
        val original = WorldViews.current
        WorldView(context).use { outer ->
            WorldView(context).use { inner ->
                val filter = WorldViewVisibility(npcs = false)
                WorldViews.withView(outer, filter) {
                    WorldViews.current.frame.submit(RenderPasses.POST) { }
                    assertFailsWith<IllegalArgumentException> {
                        WorldViews.withView(inner, WorldViewVisibility(viewer = false)) {
                            assertFalse(WorldViews.current.visibility.viewer)
                            assertTrue(WorldViews.current.visibility.npcs)
                            assertTrue(WorldViews.current.frame.isEmpty)
                            assertNotSame(outer.effects, inner.effects)
                            throw IllegalArgumentException()
                        }
                    }
                    assertSame(outer, WorldViews.current)
                    assertSame(filter, WorldViews.current.visibility)
                    assertSame(WorldViewVisibility.ALL, inner.visibility)
                    assertFalse(WorldViews.current.frame.isEmpty)
                }
                assertSame(WorldViewVisibility.ALL, outer.visibility)
            }
        }
        assertSame(original, WorldViews.current)
    }

    @Test
    fun `hiding staged objects leaves the scene available to the next pass`() {
        val context = WorldViewContext()
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            WorldSceneBinding.of(scene).attach(context)
            WorldView(context).use { view ->
                WorldViews.withView(view, WorldViewVisibility(sceneObjects = false)) {
                    assertTrue(WorldViews.current.visibleScenes().isEmpty())
                    assertSame(scene, context.snapshot().single().binding.scene)
                }
                WorldViews.withView(view) {
                    assertSame(scene, WorldViews.current.visibleScenes().single().binding.scene)
                }
            }
        }
        assertTrue(context.snapshot().isEmpty())
    }

    @Test
    fun `rotated placement retains fractions far from spawn and agrees with lighting`() {
        val origin = Vector3d(22_000_000.375, -60.25, -19_000_000.125)
        val space = SceneWorldSpace(origin, QuatF(90f.deg, Vec3f.Y_AXIS), Vec3f(2f, 1f, 1f))
        val local = Vec3f(1f, 2f, 0f)
        val eye = Vector3d(22_000_000.25, -60.0, -19_000_000.5)
        val rendered = space.relativeTo(Matrix4f(), eye.x, eye.y, eye.z)
            .transformPosition(Vector3f(local.x, local.y, local.z))
        val expected = space.toWorld(local).sub(eye)
        assertEquals(0.125f, rendered.x, 0.00001f)
        assertEquals(expected.y.toFloat(), rendered.y, 0.00001f)
        assertEquals(expected.z.toFloat(), rendered.z, 0.00001f)
    }
}
