package ru.hollowhorizon.hollowengine.client.vfx

import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Vector3d
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.client.render.lighting.SceneLight
import ru.hollowhorizon.hollowengine.client.render.lighting.SceneLightCollector
import ru.hollowhorizon.hollowengine.client.render.lighting.hasLightSources
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.ui.scene.ClientUiSceneView
import ru.hollowhorizon.hollowengine.common.config.LocalShadowQuality
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSceneView
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSurface
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.deg
import ru.hollowhorizon.hollowengine.common.vfx.*
import ru.hollowhorizon.hollowengine.common.vfx.modules.VfxUvAnimationSpec
import kotlin.test.*

class ParticleLightsTest {
    private val registrations = mutableListOf<ExtensionHandle>()

    @BeforeTest
    fun register() {
        registrations += registerVfxDescriptorsForTest(Mesh::class.java, PointLight::class.java, SpotLight::class.java)
    }

    @AfterTest
    fun unregister() {
        registrations.asReversed().forEach { it.close() }
        registrations.clear()
    }

    private fun Scene.lights(
        space: SceneWorldSpace = SceneWorldSpace.IDENTITY,
        eye: Vector3d = Vector3d(),
        scope: LocalSceneScope? = null,
    ): List<SceneLight> {
        val collector = SceneLightCollector(eye, Matrix4f(), Matrix4f().ortho(-32f, 32f, -32f, 32f, -32f, 32f))
        collector.collect(this, space, scope)
        return collector.finish()
    }

    private fun burst(count: Int, space: VfxSimulationSpace = VfxSimulationSpace.LOCAL) = VfxEmitterSpec(
        space = space,
        emission = VfxEmission(rate = VfxValue.ZERO, burst = count, maxParticles = count, loop = false),
        spawn = VfxSpawn(speed = VfxValue.ZERO),
    )

    @Test
    fun disablingShadowsKeepsBothSceneAndParticleLightsAndDropsPooledRequests() {
        Scene(ClientSceneContext()).use { scene ->
            val settings = LightShadows(enabled = true)
            scene.create("lamp").attach(PointLight(shadows = settings))
            val owner = scene.create("emitter")
            owner.attach(burst(2))
            owner.create("light").attach(PointLight(shadows = settings))
            assertNotNull(scene.vfxEffects).update(0.05f)
            val pool = mutableListOf<SceneLight>()
            for (quality in listOf(LocalShadowQuality.NORMAL, LocalShadowQuality.OFF, LocalShadowQuality.FAST)) {
                val collector = SceneLightCollector(Vector3d(), Matrix4f(), Matrix4f(), pool, quality)
                collector.collect(scene, SceneWorldSpace.IDENTITY)
                val lights = collector.finish()
                assertEquals(3, lights.size)
                assertTrue(lights.all { (it.shadow != null) == (quality != LocalShadowQuality.OFF) })
            }
        }
    }

    @Test
    fun overlappingEmissionLoopsDoNotShareShadowMaps() {
        Scene(ClientSceneContext()).use { scene ->
            val owner = scene.create("emitter")
            owner.attach(VfxEmitterSpec(
                emission = VfxEmission(rate = VfxValue.ZERO, burst = 1, duration = 0.1f, loop = true),
                spawn = VfxSpawn(speed = VfxValue.ZERO, lifetime = VfxValue.Const(1f)),
                maxStep = 0.05f,
            ))
            owner.create("light").attach(PointLight(shadows = LightShadows(enabled = true)))
            val effects = assertNotNull(scene.vfxEffects)
            effects.update(0.05f)
            val first = assertNotNull(scene.lights().single().shadow).key
            repeat(2) { effects.update(0.05f) }
            val particles = effects.emitters.single().particles
            val keys = scene.lights().map { assertNotNull(it.shadow).key }
            assertEquals(2, keys.size)
            assertEquals(particles.index[0], particles.index[1])
            assertEquals(first, keys.first())
            assertNotEquals(first, keys.last())
        }
    }

    @Test
    fun lateSpawnTrackingFollowsCompactionAndNeverReusesAnOldKeyOnRestart() {
        val particles = VfxParticles(2)
        repeat(2) { particles.allocate() }
        val first = particles.spawnId(0)
        val second = particles.spawnId(1)
        assertNotEquals(first, second)
        particles.kill(0)
        assertEquals(second, particles.spawnId(0))
        val third = particles.spawnId(particles.allocate())
        particles.clear()
        val fourth = particles.spawnId(particles.allocate())
        assertEquals(4, setOf(first, second, third, fourth).size)
    }

    @Test
    fun onlyLiveParticlesEmitAndTemplateEditsImmediatelyChangeTheLights() {
        Scene(ClientSceneContext()).use { scene ->
            val owner = scene.create("host")
            val emitter = owner.attach(burst(300))
            val group = owner.create("group")
            val lamp = group.create("lamp")
            val light = lamp.attach(PointLight(range = 1f))
            val effects = assertNotNull(scene.vfxEffects)
            assertTrue(scene.hasLightSources)
            assertTrue(scene.lights().isEmpty())
            effects.update(0.05f)
            assertEquals(300, scene.lights().size)
            assertTrue(scene.activeBindings(PointLight::class).isEmpty())
            lamp.setComponentEnabled(light, false)
            assertTrue(scene.lights().isEmpty())
            lamp.setComponentEnabled(light, true)
            group.isVisible = false
            assertTrue(scene.lights().isEmpty())
            group.isVisible = true
            lamp.localTransform.translate(2f, 0f, 0f)
            assertEquals(300, scene.lights().count { it.position.x() == 2f })
            lamp.detach(light)
            assertTrue(scene.lights().isEmpty())
            lamp.attach(SpotLight())
            assertEquals(300, scene.lights().count { it.isSpot })
            owner.setComponentEnabled(emitter, false)
            assertTrue(scene.lights().isEmpty())
            owner.setComponentEnabled(emitter, true)
            repeat(24) { effects.update(0.05f) }
            assertTrue(scene.lights().isEmpty())
        }
    }

    @Test
    fun spotUsesTheParticleMeshTransformAndTintAtLargeWorldCoordinates() {
        Scene(ClientSceneContext()).use { scene ->
            val owner = scene.create("emitter")
            owner.localTransform.translate(1f, 2f, 0f)
            owner.attach(burst(2))
            val pivot = owner.create("pivot")
            val filter = Color(1f, 0.5f, 0.25f, 0.5f)
            pivot.attach(ParticleAppearance(particle = VfxAppearance(
                color = VfxColorValue.Solid(filter),
                rotation = VfxVec3Value.of(0f, 90f, 0f),
                size = VfxVec3Value.all(2f),
            )))
            val node = pivot.create("lamp")
            node.localTransform.translate(0f, 0f, -1f)
            node.attach(Mesh())
            node.attach(SpotLight(intensity = 4f, range = 6f))
            val effects = assertNotNull(scene.vfxEffects)
            effects.update(0.05f)
            val emitter = effects.emitters.single()
            emitter.particles.positionX[1] = 0.25f
            val space = SceneWorldSpace(
                Vector3d(20_000_000.125, 62.0, -20_000_000.375),
                QuatF.rotation(90f.deg, Vec3f.Y_AXIS),
            )
            val eye = Vector3d(20_000_000.0, 62.0, -20_000_000.0)
            val lights = scene.lights(space, eye)
            assertEquals(2, lights.size)
            val stream = emitter.meshBranches.single().instances(Matrix4f(), Matrix4f(), 0)
            for ((i, light) in lights.withIndex()) {
                val transform = Matrix4f().set(stream.transforms, i * 16)
                val point = transform.getTranslation(Vector3f())
                val world = space.toWorld(Vec3f(point.x + 1f, point.y + 2f, point.z)).sub(eye)
                assertEquals(world.x.toFloat(), light.position.x(), 1e-4f)
                assertEquals(world.y.toFloat(), light.position.y(), 1e-4f)
                assertEquals(world.z.toFloat(), light.position.z(), 1e-4f)
                assertEquals(1f, light.direction.z(), 1e-4f)
                assertEquals(6f, light.range)
                assertEquals(2f, light.intensity, 1e-5f)
                assertEquals(filter.toLinear().g, light.color.y(), 1e-5f)
            }
        }
    }

    @Test
    fun particleProjectionRetainsRollAndSharesTheTemplateImage() {
        Scene(ClientSceneContext()).use { scene ->
            val owner = scene.create("emitter")
            owner.attach(burst(2).apply { modules = listOf(VfxUvAnimationSpec(columns = 2, rows = 2)) })
            val pivot = owner.create("pivot")
            pivot.attach(ParticleAppearance(
                particle = VfxAppearance(rotation = VfxVec3Value.of(0f, 0f, 90f), size = VfxVec3Value.all(2f)),
                uv = VfxUvRect(0.75f, 0f, 0.25f, 1f),
            ))
            val lamp = pivot.create("lamp")
            val image = LightProjection(TextureSource.Asset("test:frame"), aspectRatio = 2f)
            lamp.attach(Mesh())
            lamp.attach(SpotLight(projection = image, shadows = LightShadows(enabled = true)))
            val effects = assertNotNull(scene.vfxEffects)
            effects.update(0.05f)
            val emitter = effects.emitters.single()
            emitter.particles.frame[0] = 0f
            emitter.particles.frame[1] = 3f
            val mesh = emitter.meshBranches.single().instances(Matrix4f(), Matrix4f(), 0)
            val lights = scene.lights()
            assertEquals(2, lights.size)
            val lens = assertNotNull(lights.first().projector)
            assertSame(lamp, lens.owner)
            for ((i, light) in lights.withIndex()) {
                assertSame(lens, light.projector)
                assertEquals(1f, light.projectorRight.y(), 1e-4f)
                assertEquals(-1f, light.direction.z(), 1e-4f)
                val window = assertNotNull(light.projectorWindow)
                val uv = floatArrayOf(window.x(), window.y(), window.z(), window.w())
                assertContentEquals(floatArrayOf(0.75f - i * 0.25f, i * 0.5f, -0.25f, 0.5f), uv)
                assertContentEquals(mesh.uv.copyOfRange(4 * i, 4 * (i + 1)), uv)
            }
            assertNotEquals(assertNotNull(lights[0].shadow).key, assertNotNull(lights[1].shadow).key)
        }
    }

    @Test
    fun nestedEmitterInAnotherSimulationSpaceDoesNotDuplicateTheParentTemplate() {
        Scene(ClientSceneContext()).use { scene ->
            val source = scene.create("source")
            source.attach(burst(2))
            source.create("trail").attach(PointLight())
            val burst = source.create("burst")
            burst.attach(burst(3, VfxSimulationSpace.WORLD))
            burst.create("spark").attach(SpotLight())
            val effects = assertNotNull(scene.vfxEffects)
            effects.moveTo(Vec3.ZERO)
            effects.update(0.05f)
            effects.moveTo(Vec3(5.0, 0.0, 0.0))
            effects.update(0.05f)
            val lights = scene.lights(SceneWorldSpace(Vector3d(5.0, 0.0, 0.0)))
            assertEquals(2, lights.count { !it.isSpot && it.position.x() == 5f })
            assertEquals(3, lights.count { it.isSpot && it.position.x() == 0f })
            burst.enabled = false
            assertEquals(2, scene.lights().size)
        }
    }

    @Test
    fun localPreviewUsesItsOwnParticleClockAndDoesNotLightTheWorld() {
        TestComponentTypes().use { types ->
            types.register(UiSurface::class)
            types.register(UiSceneView::class)
            Scene(ClientSceneContext()).use { scene ->
                val hud = scene.create("hud").apply { addComponent<UiSurface>() }
                val panel = hud.create("panel")
                val camera = assertIs<ClientUiSceneView>(panel.addComponent<UiSceneView>())
                val source = panel.create("source").apply { attach(burst(2)) }
                source.create("lamp").attach(PointLight())
                camera.prepare(camera, 1, 0, 0f)
                camera.prepare(camera, 2, 1, 0f)
                assertEquals(2, scene.lights(scope = camera).size)
                assertTrue(scene.lights().isEmpty())
            }
        }
    }
}
