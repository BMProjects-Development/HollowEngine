package ru.hollowhorizon.hollowengine.client.editor

import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.client.decals.DecalExtents
import ru.hollowhorizon.hollowengine.client.decals.DecalGround
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDecalNode
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.textures.textureSource
import ru.hollowhorizon.hollowengine.common.utils.math.*
import kotlin.test.*

class WorldObjectBoundsTest {
    @Test
    fun automaticProjectionUsesImageAspectAndRenderedReachWithoutChangingCulling() {
        TestComponentTypes().use { types ->
            types.register(Decal::class)
            types.register(SceneCamera::class)
            Scene(ClientSceneContext()).use { scene ->
                val root = scene.create("host")
                val camera = root.create("camera").addComponent<SceneCamera> {
                    width = 128
                    height = 64
                }
                val stamp = root.create("stamp")
                stamp.localTransform.translate(0f, 0.25f, 0f)
                val decal = stamp.addComponent<Decal> {
                    material = MaterialRef.Inline(MaterialSpec(textures = mapOf(MaterialSpec.ALBEDO to stamp.textureSource(camera))))
                    width = 4f
                }
                val culling = assertNotNull(root.calculateBounds())
                val placement = TrsTransformF()
                val before = assertNotNull(root.selectionBounds(placement))
                assertEquals(2.0, before.maxZ - before.minZ, 1e-5)
                assertTrue(before.maxY - before.minY < culling.size.y)

                val runtime = assertIs<VfxDecalNode>(decal.clientRuntime)
                runtime.worldExtent = DecalExtents.of(stamp, decal, Matrix4f().translation(0f, 0.25f, 0f), DecalGround.floor())
                val visible = assertNotNull(root.selectionBounds(placement))
                assertEquals(0.25, visible.maxY, 1e-5)
                assertEquals(-DecalGround.PAST_SURFACE.toDouble(), visible.minY, 1e-5)
                assertEquals(culling, root.calculateBounds())
                decal.reach = 2f
                assertEquals(-1.75, assertNotNull(root.selectionBounds(placement)).minY, 1e-5)
            }
        }
    }

    @Test
    fun modelAndProjectionShareOneSelectionBoxWithoutTheCullingMargin() {
        TestComponentTypes().use { types ->
            types.register(Decal::class)
            types.register(Mesh::class)
            Scene(ClientSceneContext()).use { scene ->
                val root = scene.create("host")
                root.attach(Mesh())
                val stamp = root.create("stamp")
                stamp.localTransform.translate(2f, 0.25f, 0f)
                val decal = stamp.addComponent<Decal> { width = 2f }
                val runtime = assertIs<VfxDecalNode>(decal.clientRuntime)
                runtime.worldExtent = DecalExtents.of(stamp, decal, Matrix4f().translation(2f, 0.25f, 0f), DecalGround.floor())

                val placement = TrsTransformF().translate(10f, 8f, 0f)
                val bounds = assertNotNull(root.selectionBounds(placement))
                assertEquals(9.5, bounds.minX, 1e-5)
                assertEquals(13.0, bounds.maxX, 1e-5)
                assertEquals(7.5, bounds.minY, 1e-5)
                assertEquals(8.5, bounds.maxY, 1e-5)
                stamp.enabled = false
                assertEquals(10.5, assertNotNull(root.selectionBounds(placement)).maxX, 1e-5)
            }
        }
    }

    @Test
    fun projectedCornersAreTransformedOnceAcrossGroupsAndRespectChildVisibility() {
        TestComponentTypes().use { types ->
            types.register(Decal::class)
            Scene(ClientSceneContext()).use { scene ->
                val root = scene.create("host")
                val group = root.create("group")
                val stamp = group.create("stamp")
                group.localTransform.rotate(QuatF.rotation(45f.deg, Vec3f.Y_AXIS))
                stamp.localTransform.scale(Vec3f(2f, 1f, 1f))
                stamp.attach(Decal(width = 8f, length = 4f, reach = 2f))
                val placement = TrsTransformF().translate(10f, 4f, 0f).rotate(QuatF.rotation((-45f).deg, Vec3f.Y_AXIS))
                val projected = assertNotNull(root.selectionBounds(placement))
                assertEquals(2.0, projected.minX, 1e-4)
                assertEquals(18.0, projected.maxX, 1e-4)
                assertEquals(2.0, projected.minY, 1e-4)
                assertEquals(2.0, projected.maxZ, 1e-4)

                val second = group.create("box")
                second.localTransform.translate(12f, 0f, 0f)
                second.attach(Decal(width = 2f, length = 1f, reach = 1f))
                assertEquals(23.0, assertNotNull(root.selectionBounds(placement)).maxX, 1e-4)
                second.enabled = false
                assertEquals(projected, root.selectionBounds(placement))
                group.isVisible = false
                assertNull(root.selectionBounds(placement))
            }
        }
    }
}
