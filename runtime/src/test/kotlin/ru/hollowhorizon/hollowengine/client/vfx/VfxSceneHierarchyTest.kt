package ru.hollowhorizon.hollowengine.client.vfx

import net.minecraft.resources.ResourceLocation
import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDrawList
import ru.hollowhorizon.hollowengine.common.models.BuiltInMeshIds
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.MeshSource
import ru.hollowhorizon.hollowengine.common.playback.PlaybackSection
import ru.hollowhorizon.hollowengine.common.playback.TimelineEvent
import ru.hollowhorizon.hollowengine.common.scene.PrefabOp
import ru.hollowhorizon.hollowengine.common.scene.PrefabSource
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneComponentData
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.scene.SceneEdit
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefabs
import ru.hollowhorizon.hollowengine.common.scene.applyTo
import ru.hollowhorizon.hollowengine.common.scene.editComponentData
import ru.hollowhorizon.hollowengine.common.scene.migration.LegacyVfxMigration
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxComponent
import ru.hollowhorizon.hollowengine.common.vfx.VfxCurves
import ru.hollowhorizon.hollowengine.common.vfx.VfxEmission
import ru.hollowhorizon.hollowengine.common.vfx.VfxEmitterSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxKey
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeCurve
import ru.hollowhorizon.hollowengine.common.vfx.VfxPlaneSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxProperty
import ru.hollowhorizon.hollowengine.common.vfx.VfxSpawn
import ru.hollowhorizon.hollowengine.common.vfx.VfxTimelineSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxTrack
import ru.hollowhorizon.hollowengine.common.vfx.VfxTrackCurve
import ru.hollowhorizon.hollowengine.common.vfx.VfxValue
import java.io.ByteArrayOutputStream
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class VfxSceneHierarchyTest {
    private val registeredHandles = ArrayList<ExtensionHandle>()

    @BeforeTest
    fun registerDescriptors() {
        registeredHandles += registerVfxDescriptorsForTest(
            Mesh::class.java,
            VfxComponent::class.java,
            VfxCurves::class.java,
        )
    }

    @AfterTest
    fun unregisterDescriptors() {
        registeredHandles.forEach(ExtensionHandle::close)
        registeredHandles.clear()
    }

    @Test
    fun `compact timeline replacement clears inherited collections on reopen`() {
        fun clock(spec: VfxTimelineSpec) = PrefabOp.SetComponent(
            id = VfxBranch.clockId,
            component = checkNotNull(SceneComponentData.encode(VfxComponent(timeline = spec), enabled = true)),
        )

        val inherited = VfxTimelineSpec(
            duration = 10f,
            loop = false,
            tracks = listOf(VfxTrack(node = "missing")),
            events = listOf(TimelineEvent(name = "start", time = 2f)),
            sections = listOf(PlaybackSection(id = "intro", start = 1f, end = 5f)),
        )
        val base = ScenePrefab.of(ops = listOf(clock(inherited)))
        val baseId = "test_vfx_defaults:base".rl
        val source = object : PrefabSource {
            override val namespace = baseId.namespace
            override fun list() = listOf(baseId)
            override fun read(id: ResourceLocation): ScenePrefab? = base.takeIf { id == baseId }
        }

        ScenePrefabs.register(source)
        try {
            val child = ScenePrefab.of(base = baseId.toString())
            val replacement = VfxTimelineSpec(duration = 7f)
            val override = clock(replacement)
            val data = override.component.getCompound("data")
            assertEquals(setOf("timeline"), data.allKeys)
            assertEquals(setOf("duration"), data.getCompound("timeline").allKeys)
            val saved = ByteArrayOutputStream().also { child.withOp(override).write(it) }
            val reopened = VfxBranch.read(saved.toByteArray())

            Scene(SceneContext.CLIENT_DATA).use { scene ->
                val inheriting = scene.create("inheriting")
                val overriding = scene.create("overriding")
                child.applyTo(inheriting, syncOnly = false, preserveIds = true)
                reopened.applyTo(overriding, syncOnly = false, preserveIds = true)
                assertEquals(inherited, VfxBranch.clock(inheriting)?.timeline)
                assertEquals(replacement, VfxBranch.clock(overriding)?.timeline)
            }
        } finally {
            ScenePrefabs.unregister(source.namespace)
        }
    }

    @Test
    fun `a legacy asset resolves its timeline and draws through the scene transform`() {
        val legacyJson = """
            {
              "nodes": [
                {
                  "type": "hollowengine:vfx/group",
                  "id": "group",
                  "name": "group",
                  "transform": { "scale": [2.0, 1.0, 1.0] },
                  "children": [
                    {
                      "type": "hollowengine:vfx/plane",
                      "id": "plane",
                      "name": "plane",
                      "transform": { "rotation": [0.0, 0.0, 45.0] }
                    }
                  ]
                }
              ],
              "timeline": {
                "tracks": [
                  {
                    "node": "plane",
                    "property": "transform.position",
                    "curves": [
                      { "channel": 0, "keys": [ { "time": 0.0, "value": 3.0 } ] }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()
        val prefab = LegacyVfxMigration.readLegacyPrefab(legacyJson.encodeToByteArray())
        VfxEffect.fromPrefab(prefab, "scene-test").use { effect ->
            effect.update(0f)
            val parent = effect.branchNodes.first { it.name == "group" }
            val plane = effect.branchNodes.first { it.name == "plane" }
            val planeBehavior = assertNotNull(plane.vfxBehavior())
            val address = plane.address
            assertSame(parent, plane.parent)
            assertSame(plane, effect.owner.scene.resolve(address))
            assertEquals(6f, planeBehavior.worldMatrix.m03)
            assertEquals(3f, plane.localTransform.translation.x)
            val version = plane.worldVersion
            val draws = VfxDrawList()
            effect.collect(draws, Matrix4f())
            assertEquals(planeBehavior.worldMatrix.m03, draws.quads.single().batch.matrix.m30())
            val binding = assertNotNull(VfxBranch.meshBinding(plane))
            val mesh = plane.component(binding) as Mesh
            assertEquals(BuiltInMeshIds.PLANE, mesh.meshId)
            val edit = SceneEdit.Component(
                plane.address, binding, plane.editComponentData(binding, syncOnly = false),
                SceneComponentData.encode(mesh.copy(source = MeshSource.Procedural(BuiltInMeshIds.CUBE.toString())), enabled = true),
            )
            assertTrue(edit.applyTo(effect.owner))
            draws.clear()
            effect.collect(draws, Matrix4f())
            assertTrue(draws.quads.isEmpty())
            assertEquals(BuiltInMeshIds.CUBE, draws.meshes.single().geometry.id)
            assertTrue(edit.inverse().applyTo(effect.owner))
            assertEquals(BuiltInMeshIds.PLANE, (plane.component(binding) as Mesh).meshId)

            val stableRevision = plane.scene.revision
            effect.update(0f)
            assertEquals(version, plane.worldVersion)
            assertEquals(stableRevision, plane.scene.revision)
            parent.localTransform.translate(2f, 0f, 0f)
            effect.repose()
            assertSame(plane, effect.owner.scene.resolve(address))
            assertEquals(8f, planeBehavior.worldMatrix.m03)
        }
    }

    @Test
    fun `disabling a group pauses its emitter and particles keep a single template node`() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("effect")
            root.attach(VfxComponent(), id = VfxBranch.clockId)
            val group = root.create("group")
            val emitterNode = group.create("emitter")
            emitterNode.attach(
                VfxEmitterSpec(
                    emission = VfxEmission(rate = VfxValue.Const(20f), maxParticles = 128),
                    spawn = VfxSpawn(lifetime = VfxValue.Const(3f)),
                ),
                id = VfxBranch.settingsId,
            )
            val planeNode = emitterNode.create("plane")
            planeNode.attach(VfxPlaneSpec(), id = VfxBranch.settingsId)
            planeNode.attach(Mesh(BuiltInMeshIds.PLANE), id = VfxBranch.meshId)

            val effect = assertNotNull(root.vfxEffect())
            effect.update(0.25f)
            val emitter = assertNotNull(emitterNode.vfxEmitter())
            val plane = assertNotNull(planeNode.vfxBehavior())
            val particleCount = effect.particleCount
            assertTrue(particleCount > 0)
            assertSame(emitterNode, planeNode.parent)
            assertSame(planeNode, emitterNode.children.single())
            assertEquals(3, effect.branchNodes.size)

            group.setEnabled(false)
            effect.repose()
            assertFalse(plane.isNodeActive)
            val age = emitter.age
            effect.update(0.5f)
            assertEquals(age, emitter.age)
            assertEquals(particleCount, effect.particleCount)
            group.setEnabled(true)
            effect.repose()
            effect.update(0.5f)
            assertTrue(effect.particleCount > particleCount)
            assertEquals(3, effect.branchNodes.size)
        }
    }

    @Test
    fun `editing one VFX child spec preserves live particles on unrelated sibling emitters`() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("effect")
            root.attach(VfxComponent(), id = VfxBranch.clockId)

            val firstNode = root.create("first")
            firstNode.attach(
                VfxEmitterSpec(
                    emission = VfxEmission(rate = VfxValue.Const(40f), maxParticles = 128),
                    spawn = VfxSpawn(lifetime = VfxValue.Const(3f)),
                ),
                id = VfxBranch.settingsId,
            )

            val secondNode = root.create("second")
            val secondId = secondNode.attach(
                VfxEmitterSpec(
                    emission = VfxEmission(rate = VfxValue.Const(10f), maxParticles = 128),
                    spawn = VfxSpawn(lifetime = VfxValue.Const(3f)),
                ),
                id = VfxBranch.settingsId,
            )

            val effect = assertNotNull(root.vfxEffect())
            effect.update(0.25f)
            val firstEmitter = assertNotNull(firstNode.vfxEmitter())
            val beforeParticles = firstEmitter.particles.count
            val beforeAge = firstEmitter.age
            assertTrue(beforeParticles > 0)

            secondNode.setComponent(
                secondId,
                VfxEmitterSpec(
                    emission = VfxEmission(rate = VfxValue.Const(80f), maxParticles = 128),
                    spawn = VfxSpawn(lifetime = VfxValue.Const(3f)),
                ),
            )
            effect.update(0.1f)
            assertSame(firstEmitter, firstNode.vfxEmitter())
            assertTrue(firstEmitter.particles.count >= beforeParticles)
            assertTrue(firstEmitter.age > beforeAge)
        }
    }

    @Test
    fun `stored enabled tracks activate a disabled group and emitter only on their on intervals`() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("effect")
            root.attach(VfxComponent(), id = VfxBranch.clockId)
            val group = root.create("group")
            val node = group.create("emitter")
            node.attach(VfxEmitterSpec(emission = VfxEmission(rate = VfxValue.Const(40f))))
            val keys = listOf(VfxKey(0f, 1f), VfxKey(0.5f, 0f), VfxKey(1f, 1f), VfxKey(1.5f, 0f))
            val curve = VfxNodeCurve(VfxProperty.ENABLED, listOf(VfxTrackCurve(keys = keys)))
            for (target in listOf(group, node)) {
                target.attach(VfxCurves(listOf(curve)))
                target.setEnabled(false)
            }

            VfxEffect.fromPrefab(ScenePrefab.capture(root), "scene-test:enabled").use { effect ->
                val emitter = effect.emitters.single()
                effect.update(0.35f)
                assertTrue(emitter.isNodeActive)
                assertTrue(emitter.particles.count > 0)
                val beforeOff = emitter.age
                effect.update(0.30f)
                assertFalse(emitter.isNodeActive)
                assertEquals(beforeOff, emitter.age)

                effect.update(0.5f)
                assertTrue(emitter.isNodeActive)
                assertTrue(emitter.age > beforeOff)
                val afterOn = emitter.age
                effect.update(0.45f)
                assertFalse(emitter.isNodeActive)
                assertEquals(afterOn, emitter.age)
                assertFalse(emitter.owner.enabled)
            }
        }
    }

    @Test
    fun `timeline writes directly to live nodes and leaves their state on detach`() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("effect")
            val clockId = root.attach(VfxComponent(), id = VfxBranch.clockId)
            val marker = root.create("marker")
            marker.localTransform.translate(1f, 0f, 0f)
            marker.attach(VfxPlaneSpec(), id = VfxBranch.settingsId)
            marker.attach(
                VfxCurves(
                    listOf(
                        VfxNodeCurve(
                            VfxProperty.POSITION,
                            listOf(VfxTrackCurve(keys = listOf(VfxKey(0f, 5f)))),
                        ),
                        VfxNodeCurve(
                            VfxProperty.ENABLED,
                            listOf(VfxTrackCurve(keys = listOf(VfxKey(0f, 0f)))),
                        ),
                    ),
                ),
                id = VfxBranch.curvesId,
            )

            val effect = assertNotNull(root.vfxEffect())
            effect.update(0f)

            assertEquals(5f, marker.worldTransform.getTranslation().x, 1e-4f)
            assertFalse(marker.enabled)
            assertEquals(5f, marker.localTransform.translation.x, 1e-4f)

            marker.setEnabled(true)
            assertTrue(marker.enabled)
            effect.update(0f)
            assertFalse(marker.enabled)

            root.detach(clockId)
            assertEquals(5f, marker.worldTransform.getTranslation().x, 1e-4f)
            assertFalse(marker.enabled)
        }
    }
}
