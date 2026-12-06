package ru.hollowhorizon.hollowengine.client.vfx

import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.renderModel
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.render.collectDraws
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.sceneAnimatorComponent
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDrawList
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.migration.LegacyVfxMigration
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.vfx.*
import kotlin.test.*

class VfxSceneHierarchyTest {
    private val registeredHandles = ArrayList<ExtensionHandle>()

    @BeforeTest
    fun registerDescriptors() {
        registeredHandles += registerVfxDescriptorsForTest(
            Mesh::class.java,
        )
    }

    @AfterTest
    fun unregisterDescriptors() {
        registeredHandles.forEach(ExtensionHandle::close)
        registeredHandles.clear()
    }

    @Test
    fun `standalone emitter and renderer on a plain SceneObject simulate and submit to VfxRenderBucket`() {
        Scene(ClientSceneContext()).use { scene ->
            val prop = scene.create("torch")
            prop.localTransform.translate(4f, 1f, 0f)
            val emitterNode = prop.create("sparks")
            emitterNode.attach(
                VfxEmitterSpec(
                    emission = VfxEmission(rate = VfxValue.Const(40f), burst = 5, maxParticles = 64),
                    spawn = VfxSpawn(lifetime = VfxValue.Const(2f), speed = VfxValue.ZERO),
                ),
                id = VfxBranch.settingsId,
            )
            val planeNode = emitterNode.create("quad")
            planeNode.attach(VfxPlaneSpec(), id = VfxBranch.settingsId)
            planeNode.attach(Mesh(BuiltInMeshIds.PLANE), id = VfxBranch.meshId)

            val runtime = assertNotNull(scene.vfxEffects)
            runtime.update(0.2f)
            assertTrue(runtime.particleCount >= 5)

            val frame = RenderFrame(isPreview = true)
            scene.collectDraws(frame, Matrix4f())
            val bucket = assertNotNull(frame.vfxOrNull())
            assertTrue(bucket.entries.any { it.behavior.owner === planeNode })

            val draws = VfxDrawList()
            runtime.collect(draws, Matrix4f())
            assertTrue(draws.quads.isNotEmpty())
        }
    }

    @Test
    fun `standalone emitter attached to a 3D model bone follows bone animation`() {
        renderModel(
            NodeDefinition(0, "hand", mutableListOf(), TrsTransformF().translate(3f, 0f, 0f)),
        ).use { model ->
            val bone = model.sceneRoot.children.single()
            val emitterNode = bone.create("aura")
            emitterNode.attach(
                VfxEmitterSpec(
                    emission = VfxEmission(rate = VfxValue.Const(30f), burst = 3),
                    spawn = VfxSpawn(lifetime = VfxValue.Const(2f), speed = VfxValue.ZERO),
                ),
                id = VfxBranch.settingsId,
            )
            val planeNode = emitterNode.create("plane")
            planeNode.attach(VfxPlaneSpec(), id = VfxBranch.settingsId)

            val runtime = assertNotNull(model.sceneRoot.scene.vfxEffects)
            runtime.update(0.1f)
            val emitter = assertNotNull(emitterNode.vfxEmitter())
            assertEquals(3f, emitter.worldMatrix.m03, 1e-4f)
            assertTrue(runtime.particleCount >= 3)

            bone.scene.saving.muted { bone.localTransform.set(TrsTransformF().translate(9f, 2f, 0f)) }
            runtime.update(0.1f)
            assertEquals(9f, emitter.worldMatrix.m03, 1e-4f)
            assertEquals(2f, emitter.worldMatrix.m13, 1e-4f)
        }
    }

    @Test
    fun `a legacy asset migrates its timeline into AnimatorComponent and draws through the scene transform`() {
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
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("effect")
            prefab.applyTo(root)
            val animator = assertNotNull(root.sceneAnimatorComponent())
            animator.advance(AnimatorEvaluationContext().apply { time = 0f }, frame = 1L)
            val runtime = assertNotNull(scene.vfxEffects)
            runtime.update(0f)

            val parent = assertNotNull(root.children.firstOrNull { it.name == "group" })
            val plane = assertNotNull(parent.children.firstOrNull { it.name == "plane" })
            val planeBehavior = assertNotNull(plane.vfxBehavior())
            val address = plane.address
            assertSame(parent, plane.parent)
            assertSame(plane, scene.resolve(address))
            assertEquals(6f, planeBehavior.worldMatrix.m03, 1e-4f)
            assertEquals(3f, plane.localTransform.translation.x, 1e-4f)

            val draws = VfxDrawList()
            runtime.collect(draws, Matrix4f())
            assertEquals(planeBehavior.worldMatrix.m03, draws.quads.single().batch.matrix.m30(), 1e-4f)

            val binding = assertNotNull(VfxBranch.meshBinding(plane))
            val mesh = plane.component(binding) as Mesh
            assertEquals(BuiltInMeshIds.PLANE, mesh.meshId)
            val edit = SceneEdit.Component(
                plane.address, binding, plane.editComponentData(binding, syncOnly = false),
                SceneComponentData.encode(
                    mesh.copy(source = MeshSource.Procedural(BuiltInMeshIds.CUBE.toString())),
                    enabled = true
                ),
            )
            assertTrue(edit.applyTo(root))
            draws.clear()
            runtime.collect(draws, Matrix4f())
            assertTrue(draws.quads.isEmpty())
            assertEquals(BuiltInMeshIds.CUBE, draws.meshes.single().geometry.id)
            assertTrue(edit.inverse().applyTo(root))
            assertEquals(BuiltInMeshIds.PLANE, (plane.component(binding) as Mesh).meshId)

            parent.localTransform.translate(2f, 0f, 0f)
            runtime.repose()
            assertSame(plane, scene.resolve(address))
            assertEquals(8f, planeBehavior.worldMatrix.m03, 1e-4f)
        }
    }

    @Test
    fun `disabling a group pauses its emitter and particles keep a single template node`() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("effect")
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

            val runtime = assertNotNull(scene.vfxEffects)
            runtime.update(0.25f)
            val emitter = assertNotNull(emitterNode.vfxEmitter())
            val plane = assertNotNull(planeNode.vfxBehavior())
            val particleCount = runtime.particleCount
            assertTrue(particleCount > 0)
            assertSame(emitterNode, planeNode.parent)
            assertSame(planeNode, emitterNode.children.single())

            group.setEnabled(false)
            runtime.repose()
            assertFalse(plane.isNodeActive)
            val age = emitter.age
            runtime.update(0.5f)
            assertEquals(age, emitter.age)
            assertEquals(particleCount, runtime.particleCount)
            group.setEnabled(true)
            runtime.repose()
            runtime.update(0.5f)
            assertTrue(runtime.particleCount > particleCount)
        }
    }

    @Test
    fun `editing one VFX child spec preserves live particles on unrelated sibling emitters`() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("effect")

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

            val runtime = assertNotNull(scene.vfxEffects)
            runtime.update(0.25f)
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
            runtime.update(0.1f)
            assertSame(firstEmitter, firstNode.vfxEmitter())
            assertTrue(firstEmitter.particles.count >= beforeParticles)
            assertTrue(firstEmitter.age > beforeAge)
        }
    }

    @Test
    fun `authored visibility track on AnimatorComponent toggles standalone emitter visibility`() {
        val animId = "test:vfx_visibility.anim"
        val asset = AnimationAsset(
            duration = 2f,
            nodes = listOf(
                NodeAnimationTrack(
                    node = "emitter",
                    property = NodeTrackProperty.ENABLED,
                    curves = listOf(
                        TrackCurve(
                            keys = listOf(
                                CurveKey(0f, 1f),
                                CurveKey(0.5f, 0f),
                                CurveKey(1f, 1f),
                            ),
                        ),
                    ),
                    path = listOf(ScenePathSegment("group"), ScenePathSegment("emitter")),
                ),
            ),
        )
        AnimationAssets.put(animId, asset)
        try {
            Scene(ClientSceneContext()).use { scene ->
                val root = scene.create("effect")
                val group = root.create("group")
                val node = group.create("emitter")
                node.attach(VfxEmitterSpec(emission = VfxEmission(rate = VfxValue.Const(40f))))
                root.attach(
                    AnimatorComponent(
                        layers = listOf(ClipAnimationLayerSpec(id = "vis", animation = animId)),
                    ),
                )

                val animator = assertNotNull(root.sceneAnimatorComponent())
                animator.advance(AnimatorEvaluationContext().apply { time = 0f }, frame = 1L)
                assertTrue(node.enabled)

                animator.advance(AnimatorEvaluationContext().apply { time = 12f }, frame = 2L) // 0.6s
                assertFalse(node.enabled)

                animator.advance(AnimatorEvaluationContext().apply { time = 22f }, frame = 3L) // 1.1s
                assertTrue(node.enabled)
            }
        } finally {
            AnimationAssets.put(animId, AnimationAsset())
        }
    }

    @Test
    fun `template child under VfxEmitter renders as blueprint without activating child ComponentLifecycle`() {
        val animId = "test:template_child_pose.anim"
        val asset = AnimationAsset(
            duration = 2f,
            nodes = listOf(
                NodeAnimationTrack(
                    node = "plane",
                    property = NodeTrackProperty.POSITION,
                    curves = List(3) { axis ->
                        TrackCurve(
                            keys = listOf(
                                CurveKey(0f, if (axis == 0) 0f else 0f),
                                CurveKey(0.5f, if (axis == 0) 2.5f else 0f),
                            ),
                        )
                    },
                    path = listOf(ScenePathSegment("emitter"), ScenePathSegment("plane")),
                ),
            ),
        )
        AnimationAssets.put(animId, asset)
        try {
            Scene(ClientSceneContext()).use { scene ->
                val root = scene.create("effect")
                val emitterNode = root.create("emitter")
                val emitterId = emitterNode.attach(
                    VfxEmitterSpec(emission = VfxEmission(rate = VfxValue.Const(0f), burst = 1)),
                )
                val planeNode = emitterNode.create("plane")
                val planeId = planeNode.attach(VfxPlaneSpec())
                val meshId = planeNode.attach(Mesh(BuiltInMeshIds.PLANE))
                val trailNode = emitterNode.create("trail")
                trailNode.attach(VfxTrailSpec())
                val subNode = emitterNode.create("sub")
                subNode.attach(
                    VfxEmitterSpec(
                        emission = VfxEmission(rate = VfxValue.Const(0f)),
                        subEmission = VfxSubEmission(
                            event = VfxParticleEvent.SPAWN,
                            count = VfxValue.Const(2f),
                        ),
                    ),
                )
                val subPlane = subNode.create("sub_plane")
                subPlane.attach(VfxPlaneSpec())
                subPlane.attach(Mesh(BuiltInMeshIds.PLANE))
                root.attach(
                    AnimatorComponent(
                        layers = listOf(ClipAnimationLayerSpec(id = "offset", animation = animId)),
                    ),
                )

                assertTrue(planeNode.isTemplate)
                assertFalse(planeNode.isActive)
                assertTrue(scene.activeBindings(VfxPlaneSpec::class).none { it.owner === planeNode })
                assertTrue(scene.activeBindings(VfxEmitterSpec::class).none { it.owner === subNode })

                val runtime = assertNotNull(scene.vfxEffects)
                runtime.update(0.1f)
                val emitter = assertNotNull(emitterNode.vfxEmitter())
                assertEquals(1, emitter.particles.count)
                assertEquals(2, runtime.emitters.size)
                assertEquals(2, runtime.emitters[1].particles.count)

                val initialDraws = VfxDrawList()
                runtime.collect(initialDraws, Matrix4f())
                assertEquals(2, initialDraws.quads.size)
                assertEquals(3, initialDraws.quads.sumOf { it.batch.particles.count })

                // Animated child template transform affects rendered particle offsets.
                val animator = assertNotNull(root.sceneAnimatorComponent())
                animator.advance(AnimatorEvaluationContext().apply { time = 0f }, frame = 1L)
                animator.advance(AnimatorEvaluationContext().apply { time = 10f }, frame = 2L) // 0.5s -> x = 2.5
                assertEquals(2.5f, planeNode.localTransform.translation.x, 0.01f)
                val animatedDraws = VfxDrawList()
                runtime.collect(animatedDraws, Matrix4f())
                assertEquals(2, animatedDraws.quads.size)
                assertEquals(2.5f, animatedDraws.quads.first().batch.offset.x, 0.01f)

                // Mesh edit & parametric VfxPlaneSpec edit keep emitter particles alive.
                val liveCountBeforeEdit = emitter.particles.count
                planeNode.setComponent(
                    meshId,
                    Mesh(BuiltInMeshIds.CUBE, material = MaterialRef.Inline(color = Color(0.2f, 0.4f, 0.9f, 1f))),
                )
                planeNode.setComponent(
                    planeId,
                    VfxPlaneSpec(tint = VfxColorValue.Solid(Color(0.5f, 0.6f, 0.7f, 1f))),
                )
                runtime.update(0.05f)
                assertEquals(liveCountBeforeEdit, emitter.particles.count)
                val editedDraws = VfxDrawList()
                runtime.collect(editedDraws, Matrix4f())
                assertTrue(editedDraws.meshes.any { it.geometry.id == BuiltInMeshIds.CUBE })

                // Disabling child plane hides only its draws while keeping emitter active.
                planeNode.setEnabled(false)
                val disabledChildDraws = VfxDrawList()
                runtime.collect(disabledChildDraws, Matrix4f())
                assertTrue(disabledChildDraws.meshes.isEmpty())
                assertTrue(disabledChildDraws.quads.isNotEmpty()) // sub-emitter still draws

                // Re-enabling plane and removing Mesh hides meshes; disabling emitter hides all draws.
                planeNode.setEnabled(true)
                planeNode.detach(meshId)
                val noMeshDraws = VfxDrawList()
                runtime.collect(noMeshDraws, Matrix4f())
                assertTrue(noMeshDraws.meshes.isEmpty())

                emitterNode.setComponentEnabled(emitterId, false)
                val disabledEmitterDraws = VfxDrawList()
                runtime.collect(disabledEmitterDraws, Matrix4f())
                assertTrue(disabledEmitterDraws.quads.isEmpty())
                assertTrue(disabledEmitterDraws.meshes.isEmpty())
            }
        } finally {
            AnimationAssets.put(animId, AnimationAsset())
        }
    }
}
