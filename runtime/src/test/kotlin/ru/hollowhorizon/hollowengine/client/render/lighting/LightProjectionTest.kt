package ru.hollowhorizon.hollowengine.client.render.lighting

import net.minecraft.resources.ResourceLocation
import org.joml.Matrix4f
import org.joml.Vector3d
import org.joml.Vector3f
import org.joml.Vector4f
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.client.render.WorldView
import ru.hollowhorizon.hollowengine.client.render.WorldViewContext
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.client.render.decals.AtlasRegion
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.ShadowAtlas
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.ShadowMap
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.ShadowRecords
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.common.config.LocalShadowQuality
import ru.hollowhorizon.hollowengine.common.models.MaterialInstance
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.textures.*
import ru.hollowhorizon.hollowengine.common.ui.scene.textureOutputsOf
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.deg
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.nio.FloatBuffer
import kotlin.math.sqrt
import kotlin.test.*

class LightProjectionTest {
    @SchemaType
    class Screen(var width: Int = 1280, var height: Int = 720) : Component(), TextureProvider {
        override fun texture(output: String, context: TextureContext): ResourceLocation = error("Collection must not request pixels")
        override fun textureSize(output: String) = width to height
    }

    private val types = TestComponentTypes()

    @BeforeTest
    fun register() {
        types.register("test:screen".rl, Screen::class)
        types.register(PointLight::class)
        types.register(SpotLight::class)
    }

    @AfterTest
    fun unregister() = types.close()

    private fun Scene.collect(pool: MutableList<SceneLight> = arrayListOf()): List<SceneLight> {
        val collector = SceneLightCollector(Vector3d(), Matrix4f(), Matrix4f(), pool)
        collector.collect(this, SceneWorldSpace.IDENTITY)
        return collector.finish()
    }

    @Test
    fun outputSizeCanChangeWithoutEditingTheCachedLampOrRequestingPixels() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("host")
            val screen = root.addComponent<Screen>()
            val lamp = root.create("lamp")
            val output = lamp.textureSource(screen)
            val image = LightProjection(output)
            val spot = lamp.addComponent<SpotLight> { projection = image }
            root.create("other").addComponent<PointLight>()
            val pool = arrayListOf<SceneLight>()
            fun sample() = scene.collect(pool).single { it.isSpot }
            assertEquals(listOf(output), textureOutputsOf(spot))
            assertEquals(listOf(output), textureOutputsOf(ComponentConfig.snapshot(spot)))
            assertEquals(16f / 9f, assertNotNull(sample().projector).aspect)
            screen.width = 360
            assertEquals(0.5f, assertNotNull(sample().projector).aspect)
            spot.projection = image.copy(aspectRatio = 2f)
            assertEquals(2f, assertNotNull(sample().projector).aspect)
            spot.projection = null
            assertNull(sample().projector)
            assertTrue(textureOutputsOf(spot).isEmpty())
            for (invalid in listOf(LightProjection(), image.copy(fieldOfView = 180f), image.copy(aspectRatio = 0f))) {
                spot.projection = invalid
                assertFalse(scene.collect(pool).any { it.isSpot })
            }
        }
    }

    @Test
    fun materialResolutionRequestsFromAnotherConsumerCannotStretchTheProjection() {
        types.register(MaterialInstance::class)
        Scene(ClientSceneContext()).use { scene ->
            val node = scene.create("host")
            val material = node.addComponent<MaterialInstance>()
            val lamp = node.create("lamp")
            val image = LightProjection(lamp.textureSource(material, MaterialInstance.EMISSION))
            val spot = lamp.addComponent<SpotLight> { projection = image }
            fun assertAspect(expected: Float) {
                val lens = assertNotNull(scene.collect().single().projector)
                assertEquals(expected, lens.frameAspect(256, 1024))
                assertEquals(expected, lens.frameAspect(2048, 320))
                assertTrue(lens.outerCos > 0f)
            }
            assertAspect(1f)
            val screen = node.addComponent<Screen>()
            material.material = MaterialSpec(textures = mapOf(MaterialSpec.ALBEDO to node.textureSource(screen)))
            assertAspect(16f / 9f)
            spot.projection = image.copy(aspectRatio = 2.4f)
            assertAspect(2.4f)
        }
    }

    @Test
    fun adaptiveCameraUsesItsPublishedFrameAndManualAspectTakesPrecedence() {
        types.register(SceneCamera::class)
        Scene(ClientSceneContext()).use { scene ->
            val node = scene.create("host")
            val camera = node.addComponent<SceneCamera> { matchViewport = true }
            val lamp = node.create("lamp")
            val projection = LightProjection(lamp.textureSource(camera))
            val spot = lamp.addComponent<SpotLight> { this.projection = projection }
            val adaptive = assertNotNull(scene.collect().single().projector)
            assertEquals(2f, adaptive.frameAspect(2048, 1024))
            assertEquals(0f, adaptive.outerCos)
            spot.projection = projection.copy(aspectRatio = 1.5f)
            val fixed = assertNotNull(scene.collect().single().projector)
            assertEquals(1.5f, fixed.frameAspect(2048, 1024))
            assertTrue(fixed.outerCos > 0f)
        }
    }

    @Test
    fun repeatedParticleFramesRequestOneImageAtTheLargestVisibleResolution() {
        Scene(ClientSceneContext()).use { scene ->
            val owner = scene.create("host")
            val settings = LightProjection(TextureSource.Asset("test:sheet"), fieldOfView = 90f, aspectRatio = 1f)
            val lens = assertNotNull(ProjectorLens.resolve(owner, settings))
            fun lamp(depth: Float, u: Float) = SceneLight(
                Vector3f(0f, 0f, -depth), Vector3f(0f, 0f, -1f), Vector3f(1f), 1f, 8f, lens.outerCos, lens.outerCos,
            ).apply { project(lens, Vector3f(1f, 0f, 0f), Vector4f(u, 0f, 0.5f, 0.5f)) }
            val records = LightRecords()
            val lights = records.order(listOf(lamp(64f, 0f), lamp(4f, 0.5f)), 16)
            val data = FloatBuffer.allocate(records.floatCount)
            ClusteredLightBuffers().use { buffers ->
                val camera = Matrix4f().perspective(1f, 1f, 0.1f, 128f)
                val frame = SceneLightFrame(Vector3d(), 1L, Matrix4f(), camera, lights, null, false,
                    ClusterDebug.OFF, 0L, buffers, LocalShadowQuality.NORMAL)
                val requests = mutableListOf<Pair<Int, Int>>()
                records.write(frame, lights, data, 512, 512) { _, w, h ->
                    requests.add(w to h)
                    null
                }
                assertEquals(listOf(1024 to 1024), requests)
                assertEquals(data.capacity(), data.position())
            }
        }
    }

    @Test
    fun closingNestedPreviewsReleasesTheirOwnersAndRestoresTheWorldProjector() {
        Scene(ClientSceneContext()).use { scene ->
            val node = scene.create("lamp")
            val image = LightProjection(TextureSource.Asset("test:film"), aspectRatio = 2f)
            node.attach(SpotLight(projection = image, shadows = LightShadows(enabled = true)))
            WorldView(WorldViewContext()).use { view ->
                val world = WorldViews.withView(view) {
                    val collector = SceneLightCollector(Vector3d(), Matrix4f(), Matrix4f(), view.lightBuffers.pool)
                    collector.collect(scene, SceneWorldSpace.IDENTITY)
                    SceneLights.publish(collector, sky = null)
                    val light = SceneLights.current.single()
                    val preview = SceneLights.preview(scene, null, Vector3f(), Matrix4f(), Matrix4f()).use {
                        SceneLights.current.single().also {
                            assertNotSame(light, it)
                            assertSame(node, it.projector?.owner)
                            assertNull(it.shadow)
                        }
                    }
                    assertNull(preview.projector)
                    assertSame(light, SceneLights.current.single())
                    assertSame(node, light.projector?.owner)
                    assertNotNull(light.shadow)
                    light
                }
                assertNull(world.projector)
                assertNull(world.shadow)
            }
        }
    }

    @Test
    fun rolledFrameHasPerspectiveAndTheShadowMapCoversAllFourCorners() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("host")
            root.localTransform.rotate(QuatF.rotation(90f.deg, Vec3f.Z_AXIS))
            val lamp = root.create("lamp")
            lamp.attach(SpotLight(
                range = 16f, outerAngle = 0f, shadows = LightShadows(enabled = true),
                projection = LightProjection(TextureSource.Asset("test:slide"), fieldOfView = 90f, aspectRatio = 2f),
            ))
            val light = scene.collect().single()
            assertEquals(1f / sqrt(6f), light.outerCos, 1e-5f)
            val request = assertNotNull(light.shadow)
            val face = ShadowMap(request, light, 256).faces.single()
            val camera = Matrix4f().rotateX(0.4f).rotateY(-0.2f)
            val records = LightRecords()
            val lights = records.order(listOf(light), 7)
            val data = FloatBuffer.allocate(records.floatCount)
            ClusteredLightBuffers().use { buffers ->
                val frame = SceneLightFrame(Vector3d(), 1L, camera, Matrix4f(), lights, null, false,
                    ClusterDebug.OFF, 0L, buffers, LocalShadowQuality.NORMAL)
                val region = AtlasRegion(640, 320, hdr = true).apply {
                    tileWidth = 1024
                    tileHeight = 512
                }
                records.write(frame, lights, data, 800, 600) { _, w, h ->
                    assertEquals(2 * h, w)
                    region
                }
                region.publish()
            }
            assertEquals(1f, data[15])
            val axis = camera.transformDirection(light.direction, Vector3f())
            for (x in listOf(-1f, 1f)) for (y in listOf(-1f, 1f)) {
                for (depth in listOf(1f, 4f)) {
                    // The image's right points along world +Y and its bottom along world +X.
                    val ray = Vector3f(y, x * 2f, -1f).mul(depth)
                    assertTrue(face.matrix.testPoint(ray.x, ray.y, ray.z))
                    camera.transformDirection(ray)
                    fun uv(row: Int) = 0.5f + ray.dot(data[row], data[row + 1], data[row + 2]) / ray.dot(axis)
                    assertEquals(0.5f + 0.5f * x, uv(12), 1e-5f)
                    assertEquals(0.5f + 0.5f * y, uv(16), 1e-5f)
                }
            }
        }
    }

    @Test
    fun missingImageLeavesAnEmptyProjectionAfterTheShadowedPrefixEvenAtTheBufferLimit() {
        Scene(ClientSceneContext()).use { scene ->
            scene.create("lamp").attach(SpotLight(
                shadows = LightShadows(enabled = true),
                projection = LightProjection(TextureSource.Asset("test:movie"), aspectRatio = 1.5f),
            ))
            scene.create("point").addComponent<PointLight>()
            WorldView(WorldViewContext()).use { view ->
                WorldViews.withView(view) {
                    val collector = SceneLightCollector(Vector3d(), Matrix4f(), Matrix4f())
                    collector.collect(scene, SceneWorldSpace.IDENTITY)
                    SceneLights.publish(collector, sky = null)
                    val frame = assertNotNull(view.sceneLights)
                    val light = frame.lights.single { it.isSpot }
                    val request = assertNotNull(light.shadow)
                    val atlas = ShadowAtlas()
                    request.map = ShadowMap(request, light, 128).apply { faces.single().base = atlas.allocate(128) }
                    val records = LightRecords()
                    val lights = frame.lights.sortedBy { it.isSpot }
                    val count = ShadowRecords.STRIDE + 2 * 3 + 4
                    assertFalse(records.order(lights, 9).any { it.isSpot })
                    records.order(lights, count - 1)
                    assertEquals(0, records.shadowCount)
                    val data = records.order(lights, count)
                    assertSame(light, data.first())
                    val buffer = FloatBuffer.allocate(count * 4)
                    repeat(buffer.capacity()) { buffer.put(it, Float.NaN) }
                    records.write(frame, data, buffer, 1920, 1080) { _, _, _ -> null }
                    assertEquals(buffer.capacity(), buffer.position())
                    assertEquals(-1f, buffer[7])
                    for (i in buffer.capacity() - 16 until buffer.capacity()) assertEquals(0f, buffer[i])
                }
            }
        }
    }
}
