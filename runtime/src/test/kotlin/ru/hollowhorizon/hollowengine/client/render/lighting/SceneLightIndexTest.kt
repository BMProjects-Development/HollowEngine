package ru.hollowhorizon.hollowengine.client.render.lighting

import org.joml.FrustumIntersection
import org.joml.Matrix4f
import org.joml.Vector3d
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.client.render.WorldView
import ru.hollowhorizon.hollowengine.client.render.WorldViewContext
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.ShadowAtlas
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.ShadowMap
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.ShadowRecords
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.common.models.animationSchema
import ru.hollowhorizon.hollowengine.common.models.writeAnimationValue
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.deg
import java.nio.FloatBuffer
import kotlin.test.*

class SceneLightIndexTest {
    private val types = TestComponentTypes()
    private val frustum = FrustumIntersection(Matrix4f())
    private val eye = Vector3d()
    private val space = SceneWorldSpace.IDENTITY

    @BeforeTest
    fun register() {
        types.register(PointLight::class)
        types.register(SpotLight::class)
    }

    @AfterTest
    fun unregister() = types.close()

    private fun SceneLightIndex.candidates(frame: Long, scope: LocalSceneScope? = null) = buildList {
        collect(space, eye, frustum, scope, frame) { add(it.source) }
    }

    @Test
    fun cameraBobbingCannotMoveAReceiverRelativeToItsShadowMap() {
        val origin = Vector3d(3_000_000.0, 100.0, -3_000_000.0)
        val projection = Matrix4f().perspective(1.2f, 1.5f, 0.05f, 768f)
        val records = ShadowRecords()
        val data = FloatBuffer.allocate(ShadowRecords.STRIDE * 4)
        Scene(ClientSceneContext()).use { scene ->
            scene.create("lamp").attach(PointLight(shadows = LightShadows(enabled = true)))
            WorldView(WorldViewContext()).use { view ->
                WorldViews.withView(view) {
                    for (shift in listOf(-0.06f, 0f, 0.06f)) {
                        val camera = Matrix4f().translation(0.02f, shift, 0f).rotateZ(shift).rotateX(0.4f)
                        val eye = Vector3d(origin).add(0.0, 3.0, 8.0)
                        val lights = SceneLightCollector(eye, camera, projection)
                        lights.collect(scene, SceneWorldSpace(origin))
                        SceneLights.publish(lights, sky = null)
                        val frame = assertNotNull(view.sceneLights)
                        val light = frame.lights.single()
                        val request = assertNotNull(light.shadow)
                        val atlas = ShadowAtlas()
                        request.map = ShadowMap(request, light, 128).apply {
                            faces.forEach { it.base = atlas.allocate(128) }
                        }
                        records.order(frame.lights, ShadowRecords.STRIDE)
                        records.write(frame, data.clear())
                        val floor = camera.transformPosition(Vector3f(0f, -4.55f, -8f))
                        val ray = frame.viewToWorld.transform(floor.sub(data[0], data[1], data[2]))
                        assertTrue(ray.equals(Vector3f(0f, -1.55f, 0f), 2e-6f), "Ray at offset $shift is $ray")
                    }
                }
            }
        }
    }

    @Test
    fun runtimePoseChangesAndReparentingInvalidateOnlyTheMovingBranch() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("host")
            val bone = root.create("bone").apply { localTransform.translate(48f, 0f, 0f) }
            val lamp = bone.create("light")
            val light = lamp.addComponent<SpotLight>()
            val other = root.create("other").apply { localTransform.translate(-64f, 0f, 0f) }
            other.addComponent<PointLight>()
            val index = scene.extension { SceneLightIndex(scene) }
            assertTrue(index.candidates(0).isEmpty())

            bone.localTransform.translate(-48f, 0f, 0f)
            assertEquals(listOf<LightSource>(light), index.candidates(1))
            lamp.reparent(other)
            assertEquals(listOf<LightSource>(light), index.candidates(1))
            assertTrue(index.candidates(2).isEmpty())
            lamp.reparent(root)
            assertEquals(listOf<LightSource>(light), index.candidates(3))
            assertEquals(listOf<LightSource>(light), index.candidates(4))
        }
    }

    @Test
    fun automaticRangeTracksIntensityAndManualRangeDoesNot() {
        Scene(ClientSceneContext()).use { scene ->
            val node = scene.create("light").apply { localTransform.translate(50f, 0f, 0f) }
            val light = node.addComponent<PointLight>()
            val index = scene.extension { SceneLightIndex(scene) }
            assertTrue(index.candidates(0).isEmpty())
            light.intensity = 64f
            assertSame(light, index.candidates(1).single())
            assertSame(light, index.candidates(2).single())
            light.useManualRange(1f)
            index.candidates(3)
            assertTrue(index.candidates(4).isEmpty())
            light.intensity = 100f
            assertTrue(index.candidates(5).isEmpty())
            light.range = 55f
            assertSame(light, index.candidates(6).single())
            assertSame(light, index.candidates(7).single())
            light.range = null
            light.intensity = 1f
            index.candidates(8)
            assertTrue(index.candidates(9).isEmpty())
            light.intensity = 100f
            assertSame(light, index.candidates(10).single())
        }
    }

    @Test
    fun cachedSamplesFollowLocalAnimationAndDifferentCameraPlacements() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("host")
            val lamp = root.create("lamp")
            val light = lamp.addComponent<SpotLight>()
            root.create("other").addComponent<PointLight>()
            fun sample(placement: SceneWorldSpace = space): SceneLight {
                val collector = SceneLightCollector(eye, Matrix4f(), Matrix4f())
                collector.collect(scene, placement)
                return collector.finish().single { it.isSpot }
            }
            assertEquals(-1f, sample().direction.z(), 1e-5f)
            val color = Color(0.5f, 0.1f, 0.25f, 0.75f)
            light.writeAnimationValue(requireNotNull(light.animationSchema()).property("color"), color)
            light.intensity = 2f
            light.innerAngle = 0f
            light.outerAngle = 60f
            val changed = sample()
            assertEquals(1.5f, changed.intensity)
            assertEquals(color.toLinear().r, changed.color.x(), 1e-5f)
            assertEquals(1f, changed.innerCos, 1e-5f)
            assertEquals(0.5f, changed.outerCos, 1e-5f)
            lamp.localTransform.translate(1f, 0f, 0f)
            val turn = QuatF.rotation(90f.deg, Vec3f.Y_AXIS)
            val rotated = sample(SceneWorldSpace(Vector3d(0.0, 0.0, 1.0), turn))
            assertEquals(0f, rotated.position.z(), 1e-5f)
            assertEquals(-1f, rotated.direction.x(), 1e-5f)
            root.localTransform.rotate(turn)
            assertEquals(-1f, sample().position.z(), 1e-5f)
            assertEquals(-1f, sample().direction.x(), 1e-5f)
        }
    }

    private class Room : Component(), LocalSceneScope

    @Test
    fun activeMembershipFollowsVisibilityScopesAndRemoval() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("host")
            val lamp = root.create("light")
            val light = lamp.addComponent<PointLight>()
            val room = Room()
            val nested = root.create("room")
            nested.attachLocal(room)
            val other = nested.create("other").addComponent<SpotLight>()
            fun visible(scope: LocalSceneScope? = null) = buildList {
                scene.forEachVisibleLight(space, eye, frustum, scope, LightSample()) { add(it.source) }
            }
            assertSame(light, visible().single())
            assertSame(other, visible(room).single())
            root.isVisible = false
            assertTrue(visible().isEmpty())
            assertTrue(visible(room).isEmpty())
            root.isVisible = true
            lamp.reparent(nested)
            assertTrue(visible().isEmpty())
            assertEquals(setOf<LightSource>(light, other), visible(room).toSet())
            nested.enabled = false
            assertTrue(visible(room).isEmpty())
            nested.enabled = true
            lamp.setComponentEnabled(light.componentId, false)
            assertSame(other, visible(room).single())
            lamp.setComponentEnabled(light.componentId, true)
            assertEquals(2, visible(room).size)
            lamp.detach(light.componentId)
            val fresh = lamp.addComponent<PointLight>(id = light.componentId)
            assertEquals(setOf<LightSource>(fresh, other), visible(room).toSet())
            val index = assertNotNull(scene.extensionOrNull<SceneLightIndex>())
            nested.remove()
            assertTrue(index.candidates(1, room).isEmpty())
            assertFalse(scene.hasLightSources)
        }
    }

    @Test
    fun externalParentMovementCanBringACulledLightBackIntoView() {
        val parent = object : SceneTransformParent {
            override val matrix = MutableMat4f().setIdentity().translate(128f, 0f, 0f)
            override var version = 0
        }
        Scene(ClientSceneContext(), parent).use { scene ->
            val light = scene.create("light").addComponent<PointLight>()
            val index = scene.extension { SceneLightIndex(scene) }
            assertTrue(index.candidates(0).isEmpty())
            parent.matrix.setIdentity()
            parent.version++
            assertSame(light, index.candidates(1).single())
            assertSame(light, index.candidates(2).single())
        }
    }
}
