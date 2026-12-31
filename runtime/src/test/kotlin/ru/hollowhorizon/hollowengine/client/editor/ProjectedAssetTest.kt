package ru.hollowhorizon.hollowengine.client.editor

import net.minecraft.core.Direction
import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.client.decals.DecalExtents
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.media.VideoPlayerComponent
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.common.textures.textureSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame

class ProjectedAssetTest {
    private fun Decal.albedo() = assertIs<MaterialRef.Inline>(material).material.textures.getValue(MaterialSpec.ALBEDO)

    @Test
    fun droppedVideoUsesThePlayerInEachPrefabInstance() {
        TestComponentTypes().use { types ->
            types.register(Decal::class)
            types.register(VideoPlayerComponent::class)
            val prefab = projectedAssetPrefab("test:videos/demo.mp4", Direction.EAST)
            Scene(SceneContext.CLIENT_DATA).use { scene ->
                fun place(name: String): SceneObject {
                    val root = scene.create(name)
                    prefab.applyTo(root)
                    return assertNotNull(root.child("decal"))
                }

                val a = place("a")
                val b = place("b")
                val first = assertNotNull(a.componentOfType<VideoPlayerComponent>())
                val second = assertNotNull(b.componentOfType<VideoPlayerComponent>())
                val link = assertIs<TextureSource.Output>(assertNotNull(a.componentOfType<Decal>()).albedo())
                val copy = assertIs<TextureSource.Output>(assertNotNull(b.componentOfType<Decal>()).albedo())
                assertNotSame(first, second)
                assertSame(first, link.resolve(a))
                assertSame(second, copy.resolve(b))
                assertNotSame(first, copy.resolve(b))
                a.detach(first.componentId)
                assertNull(link.resolve(a))
                assertSame(second, copy.resolve(b))
            }
        }
    }

    @Test
    fun droppedImageStaysAnAssetWithoutMediaComponents() {
        TestComponentTypes().use { types ->
            types.register(Decal::class)
            val image = "test:textures/mark.png"
            val prefab = projectedAssetPrefab(image, Direction.UP)
            Scene(SceneContext.CLIENT_DATA).use { scene ->
                val root = scene.create("host")
                prefab.applyTo(root)
                val node = assertNotNull(root.child("decal"))
                val decal = assertNotNull(node.componentOfType<Decal>())
                assertEquals(TextureSource.Asset(image), decal.albedo())
                val saved = assertNotNull(SceneComponentData.encode(decal, enabled = true, syncOnly = false))
                val restored = scene.create("restored")
                SceneComponentData.set(restored, decal.componentId, saved, syncOnly = false)
                assertEquals(decal.albedo(), assertNotNull(restored.componentOfType<Decal>()).albedo())
                assertNull(node.componentOfType<VideoPlayerComponent>())
            }
        }
    }

    @Test
    fun automaticLengthTracksTheLiveOutputAndRespectsManualOverrides() {
        TestComponentTypes().use { types ->
            types.register(SceneCamera::class)
            types.register(Decal::class)
            Scene(ClientSceneContext()).use { scene ->
                val host = scene.create("host")
                val camera = host.create("camera").addComponent<SceneCamera> {
                    width = 128
                    height = 64
                }
                val stamp = host.create("stamp")
                val decal = stamp.addComponent<Decal> {
                    material = MaterialRef.Inline(MaterialSpec(textures = mapOf(MaterialSpec.ALBEDO to stamp.textureSource(camera))))
                    width = 4f
                    reach = 1f
                }
                fun length() = DecalExtents.of(stamp, decal, Matrix4f(), null).length
                assertEquals(2f, length())
                camera.height = 192
                assertEquals(6f, length())
                decal.length = 5f
                camera.height = 96
                assertEquals(5f, length())
                decal.length = null
                assertEquals(3f, length())
                camera.sceneObject!!.remove()
                assertEquals(4f, length())
            }
        }
    }
}
