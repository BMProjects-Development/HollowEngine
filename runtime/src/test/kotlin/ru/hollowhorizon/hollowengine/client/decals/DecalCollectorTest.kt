package ru.hollowhorizon.hollowengine.client.decals

import org.joml.Matrix4f
import org.joml.Vector3d
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.client.render.lighting.SceneLightCollector
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.vfx.registerVfxDescriptorsForTest
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDrawList
import ru.hollowhorizon.hollowengine.client.vfx.vfxEffects
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.textures.textureSource
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.vfx.*
import ru.hollowhorizon.hollowengine.common.vfx.modules.VfxUvAnimationSpec
import kotlin.test.*

class DecalCollectorTest {
    private val registrations = mutableListOf<ExtensionHandle>()
    private val paint = MaterialRef.Resource("test:paint.material")

    @BeforeTest
    fun register() {
        registrations += registerVfxDescriptorsForTest(SceneCamera::class.java)
    }

    @AfterTest
    fun unregister() {
        registrations.asReversed().forEach { it.close() }
        registrations.clear()
    }

    private fun Scene.decals(
        eye: Vector3d = Vector3d(), space: SceneWorldSpace = SceneWorldSpace.IDENTITY,
        scope: LocalSceneScope? = null,
    ): List<SceneDecal> {
        val collector = DecalCollector(eye, Matrix4f(), Matrix4f())
        collector.collect(this, space, scope)
        return collector.finish()
    }

    @Test
    fun movingOrResizingDistantSourcesCanBringTheirProjectionIntoView() {
        Scene(ClientSceneContext()).use { scene ->
            val bone = scene.create("host").create("bone")
            bone.localTransform.translate(48f, 0f, 0f)
            val stamp = bone.create("stamp")
            val decal = stamp.addComponent<Decal> {
                material = paint
                reach = 1f
                length = 1f
            }
            val second = scene.create("second")
            second.localTransform.translate(-64f, 0f, 0f)
            second.attach(Decal(material = paint, reach = 1f))
            assertTrue(scene.decals().isEmpty())
            decal.width = 96f
            assertSame(decal, scene.decals().single().spec)
            decal.width = 1f
            assertTrue(scene.decals().isEmpty())
            bone.localTransform.translate(-48f, 0f, 0f)
            assertSame(decal, scene.decals().single().spec)
            bone.isVisible = false
            assertTrue(scene.decals().isEmpty())
            bone.isVisible = true
            stamp.localTransform.scale(Vec3f(0f, 1f, 1f))
            assertTrue(scene.decals().isEmpty())
            stamp.remove()
            assertTrue(scene.decals().isEmpty())
        }
    }

    @Test
    fun scaledSceneRadiiAndPerCameraPlacementPreserveFractionsAtWorldBorder() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("root")
            root.attach(Decal(material = paint, width = 8f, length = 2f, reach = 2f))
            root.attach(Decal())
            val where = Vector3d(20_000_000.125, 62.0, -20_000_000.375)
            val space = SceneWorldSpace(where, scale = Vec3f(4f, 1f, 1f))
            val camera = Vector3d(19_999_985.0, 62.0, -20_000_000.0)
            val cube = scene.decals(camera, space).single().cube
            assertEquals(15.125f, cube.m30(), 1e-6f)
            assertEquals(-0.375f, cube.m32(), 1e-6f)
            assertTrue(scene.decals(Vector3d(camera).sub(4.0, 0.0, 0.0), space).isEmpty())
            assertEquals(0f, scene.decals(where, space).single().cube.m30(), 1e-6f)
        }
    }

    @Test
    fun prioritiesAcrossScenesAreIndependentOfTraversalAndDuplicateSubmissions() {
        Scene(ClientSceneContext()).use { a ->
            Scene(ClientSceneContext()).use { b ->
                val first = Decal(material = paint, priority = 5, reach = 2f, angleLimit = 60f)
                val second = Decal(material = paint, priority = -1, reach = 1f)
                a.create("over").attach(first)
                b.create("under").attach(second)
                fun collect(): List<SceneDecal> {
                    val collector = SceneLightCollector(Vector3d(), Matrix4f(), Matrix4f())
                    for (scene in listOf(a, b, a)) collector.collect(scene, SceneWorldSpace.IDENTITY)
                    return collector.finishDecals()
                }
                val draws = collect()
                assertEquals(listOf(second, first), draws.map { it.spec })
                assertEquals(0.5f, draws.last().angleCos, 1e-6f)
                first.priority = -2
                assertEquals(listOf(first, second), collect().map { it.spec })
            }
        }
    }

    @Test
    fun liveCameraAspectCanExtendAnOffscreenDecalWithoutAComponentEdit() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("host")
            val camera = root.create("camera").addComponent<SceneCamera> {
                width = 128
                height = 64
            }
            val node = root.create("stamp")
            node.localTransform.translate(0f, 0f, 5f)
            val material = MaterialRef.Inline(MaterialSpec(textures = mapOf(MaterialSpec.ALBEDO to node.textureSource(camera))))
            node.attach(Decal(material = material, width = 4f, reach = 1f))
            root.attach(Decal())
            assertTrue(scene.decals().isEmpty())
            camera.height = 384
            assertEquals(-6f, scene.decals().single().cube.m12(), 1e-6f)
            camera.sceneObject!!.remove()
            assertTrue(scene.decals().isEmpty())
        }
    }

    private class Room : Component(), LocalSceneScope

    @Test
    fun localScopeNeverProjectsIntoTheParentWorld() {
        Scene(ClientSceneContext()).use { scene ->
            val host = scene.create("host")
            val panel = host.create("panel")
            val room = Room()
            panel.attachLocal(room)
            val label = panel.create("label")
            val local = Decal(material = paint)
            label.attach(local)
            val outside = Decal(material = paint, reach = 1f)
            host.attach(outside)
            assertSame(outside, scene.decals().single().spec)
            assertSame(local, scene.decals(scope = room).single().spec)
            local.reach = 1f
            label.reparent(host)
            assertEquals(setOf(local, outside), scene.decals().map { it.spec }.toSet())
            assertTrue(scene.decals(scope = room).isEmpty())
        }
    }

    @Test
    fun particlesShareNestedPoseAndColorWithPreviewAndNeverProjectFromTheTemplate() {
        Scene(ClientSceneContext()).use { scene ->
            val node = scene.create("source")
            val emitter = node.attach(VfxEmitterSpec(
                space = VfxSimulationSpace.LOCAL,
                emission = VfxEmission(rate = VfxValue.ZERO, burst = 3),
                spawn = VfxSpawn(speed = VfxValue.ZERO),
                modules = listOf(VfxUvAnimationSpec(columns = 2, rows = 1)),
            ))
            val group = node.create("group")
            group.localTransform.translate(0.5f, 0f, 0f)
            group.attach(ParticleAppearance(particle = VfxAppearance(
                size = VfxVec3Value.all(2f), color = VfxColorValue.Solid(Color(0.5f, 1f, 1f, 0.5f)),
            ), uv = VfxUvRect(u0 = 1f, u1 = 0f)))
            val stamp = group.create("stamp")
            stamp.localTransform.translate(0f, 0f, 0.125f)
            stamp.attach(Decal(material = paint, width = 2f, reach = 1f, particle = VfxAppearance(
                size = VfxVec3Value.all(0.5f), color = VfxColorValue.Solid(Color(1f, 0.25f, 1f, 0.5f)),
            )))
            val runtime = assertNotNull(scene.vfxEffects)
            assertTrue(scene.hasDecalSources)
            assertTrue(scene.decals().isEmpty())
            runtime.update(0.05f)
            runtime.emitters.single().particles.frame[1] = 1f
            val decals = scene.decals()
            val preview = VfxDrawList().also { runtime.collect(it, Matrix4f()) }
            assertEquals(3, decals.size)
            assertEquals(decals.size, preview.decals.size)
            for ((i, decal) in decals.withIndex()) {
                val source = decal.cube.transformPosition(Vector3f(0f, 0f, -1f))
                assertEquals(0.5f, source.x, 1e-6f)
                assertEquals(0.125f, source.z, 1e-6f)
                assertTrue(preview.decals[i].placement.getTranslation(Vector3f()).equals(source, 1e-6f))
                assertEquals(0.5f, decal.tint.x, 1e-6f)
                assertEquals(0.25f, decal.tint.y, 1e-6f)
                assertEquals(0.25f, decal.tint.w, 1e-6f)
                val uv = assertNotNull(decal.uv)
                assertEquals(if (i == 1) 0.5f else 1f, uv.x())
                assertEquals(-0.5f, uv.z())
                assertEquals(uv, preview.decals[i].uv)
                assertEquals(-2f, decal.cube.m12(), 1e-6f)
            }
            group.isVisible = false
            assertTrue(scene.decals().isEmpty())
            group.isVisible = true
            node.setComponentEnabled(emitter, false)
            assertTrue(scene.decals().isEmpty())
        }
    }
}
