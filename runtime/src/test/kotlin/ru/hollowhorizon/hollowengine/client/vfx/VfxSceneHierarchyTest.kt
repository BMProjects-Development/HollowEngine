package ru.hollowhorizon.hollowengine.client.vfx

import org.joml.Matrix4d
import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.client.decals.DecalDraw
import ru.hollowhorizon.hollowengine.client.decals.decalsOrNull
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.renderModel
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.render.collectDraws
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.sceneAnimatorComponent
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDrawList
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.deg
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
    fun `emitter restrictions cover nested groups and check both attachment orders`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val root = scene.create("root")
            val emitter = root.create("emitter")
            val id = emitter.attach(VfxEmitterSpec())
            emitter.attachLocal(ChildOf())
            val group = emitter.create("group")
            val plane = group.create("plane")
            plane.attach(VfxPlaneSpec())
            plane.attach(Mesh(BuiltInMeshIds.PLANE))
            group.create("nested").attach(VfxEmitterSpec())
            assertFailsWith<IllegalArgumentException> { plane.attachLocal(ChildOf()) }
            assertFalse(SceneEdit.Source(plane.address, null, SceneSource("test:model.gltf")).applyTo(root))
            val other = root.create("other")
            val branch = other.create("branch")
            branch.create("child").attachLocal(ChildOf())
            assertFailsWith<IllegalArgumentException> { other.attach(VfxEmitterSpec()) }
            assertFailsWith<IllegalArgumentException> { branch.reparent(group) }
            assertSame(other, branch.parent)
            emitter.setComponentEnabled(id, false)
            assertFailsWith<IllegalArgumentException> { group.attachLocal(ChildOf()) }
            assertTrue(emitter.detach(id))
            branch.reparent(group)
            assertSame(group, branch.parent)
        }
    }

    @Test
    fun `standalone decals apply color and opacity once and ignore the particle appearance`() {
        Scene(ClientSceneContext()).use { scene ->
            val stamp = scene.create("stamp").addComponent<Decal> {
                color = VfxColorValue.Solid(Color(0.25f, 0.5f, 1f, 0.5f))
                opacity = VfxValue.Const(0.5f)
                particle = VfxAppearance(size = VfxVec3Value.all(3f))
            }
            fun render() = RenderFrame(isPreview = true).also { scene.collectDraws(it, Matrix4f()) }
            val draw = assertNotNull(render().decalsOrNull()).draws.single()
            assertContentEquals(floatArrayOf(0.25f, 0.5f, 1f, 0.25f), draw.tint)
            assertEquals(1f, draw.placement.m00())
            stamp.opacity = VfxValue.ZERO
            assertTrue(render().decalsOrNull()?.draws.orEmpty().isEmpty())
        }
    }

    @Test
    fun `two decals on one node keep independent particle sizes`() {
        Scene(ClientSceneContext()).use { scene ->
            val emitter = scene.create("emitter")
            emitter.attach(VfxEmitterSpec(emission = VfxEmission(rate = VfxValue.ZERO, burst = 1)))
            val node = emitter.create("stamp")
            val small = node.addComponent<Decal> {
                particle = VfxAppearance(size = VfxVec3Value.all(0.5f))
            }
            val large = node.addComponent<Decal>()
            val runtime = assertNotNull(scene.vfxEffects)
            runtime.update(0.05f)
            val draws = VfxDrawList()
            runtime.collect(draws, Matrix4f())
            assertEquals(0.5f, draws.decals.single { it.spec === small }.placement.m00(), 0.001f)
            assertEquals(1f, draws.decals.single { it.spec === large }.placement.m00(), 0.001f)
        }
    }

    @Test
    fun `a decal draws once per particle and never leaves a standalone projection under a disabled emitter`() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("splashes")
            val emitter = root.attach(
                VfxEmitterSpec(
                    emission = VfxEmission(rate = VfxValue.ZERO, burst = 3),
                    spawn = VfxSpawn(lifetime = VfxValue.Const(2f), speed = VfxValue.ZERO),
                )
            )
            val stamp = root.create("stamp")
            val decal = stamp.addComponent<Decal> { width = 2f }
            val runtime = assertNotNull(scene.vfxEffects)
            fun draws(): List<DecalDraw> {
                runtime.update(0.05f)
                return VfxDrawList().also { runtime.collect(it, Matrix4f()) }.decals
            }

            val first = draws()
            assertEquals(3, first.size)
            assertTrue(first.all { it.spec.width == 2f && !it.carried })
            decal.opacity = VfxValue.Const(0.25f)
            decal.color = VfxColorValue.Solid(Color(0.5f, 1f, 1f, 1f))
            val edited = draws()
            assertEquals(3, edited.size)
            val tint = assertNotNull(edited.first().tint)
            assertEquals(0.5f, tint[0], 0.001f)
            assertEquals(0.25f, tint[3], 0.001f)

            root.setComponentEnabled(emitter, false)
            assertTrue(draws().isEmpty())
            root.detach(emitter)
            assertTrue(draws().single().carried)
        }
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

            bone.localTransform.set(TrsTransformF().translate(9f, 2f, 0f))
            runtime.update(0.1f)
            assertEquals(9f, emitter.worldMatrix.m03, 1e-4f)
            assertEquals(2f, emitter.worldMatrix.m13, 1e-4f)
        }
    }

    @Test
    fun `turning an entity moves the nozzle but leaves world particles at their previous position`() {
        Scene(ClientSceneContext()).use { scene ->
            val node = scene.create("emitter")
            node.localTransform.translate(1f, 0f, 0f)
            node.addComponent<VfxEmitterSpec> {
                emission = VfxEmission(rate = VfxValue.ZERO, burst = 1)
                spawn = VfxSpawn(speed = VfxValue.ZERO)
            }
            val runtime = assertNotNull(scene.vfxEffects)
            val emitter = assertNotNull(node.vfxEmitter())
            runtime.orient(Matrix4d().rotationY(Math.PI / 2))
            runtime.update(0.01f)
            assertEquals(1, emitter.particles.count)
            assertEquals(-1f, emitter.particles.positionZ[0], 0.0001f)
            assertEquals(1f, emitter.toEffectSpace(0, MutableVec3f()).x, 0.0001f)
            runtime.orient(Matrix4d())
            runtime.repose()
            assertEquals(1f, emitter.position.x, 0.0001f)
            assertEquals(-1f, emitter.toEffectSpace(0, MutableVec3f()).z, 0.0001f)
        }
    }

    @Test
    fun `world emission can stay upright while the attachment point turns with the hand`() {
        Scene(ClientSceneContext()).use { scene ->
            val hand = scene.create("hand")
            hand.localTransform.rotate(90f.deg, Vec3f.Z_AXIS)
            val node = hand.create("flame")
            node.localTransform.translate(1f, 0f, 0f)
            val spec = node.addComponent<VfxEmitterSpec> {
                space = VfxSimulationSpace.WORLD
                emission = VfxEmission(rate = VfxValue.ZERO, burst = 1)
            }
            val runtime = assertNotNull(scene.vfxEffects)
            val emitter = assertNotNull(node.vfxEmitter())
            runtime.update(0.01f)
            assertEquals(-1f, emitter.particles.velocityX[0], 0.0001f)
            spec.inheritRotation = false
            runtime.restart()
            runtime.update(0.01f)
            assertEquals(0f, emitter.position.x, 0.0001f)
            assertEquals(1f, emitter.position.y, 0.0001f)
            assertEquals(0f, emitter.particles.velocityX[0], 0.0001f)
            assertEquals(1f, emitter.particles.velocityY[0], 0.0001f)
            node.localTransform.rotate(-90f.deg, Vec3f.Z_AXIS)
            runtime.repose()
            runtime.repose()
            assertEquals(1f, emitter.worldMatrix.m13, 0.0001f)
            assertEquals(1f, emitter.worldMatrix.m01, 0.0001f)
            assertEquals(1f, emitter.particles.velocityY[0], 0.0001f)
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

            group.enabled = false
            runtime.repose()
            assertFalse(plane.isNodeActive)
            val age = emitter.age
            runtime.update(0.5f)
            assertEquals(age, emitter.age)
            assertEquals(particleCount, runtime.particleCount)
            group.enabled = true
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
                    target = SceneAddress.self("group", "emitter"),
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
                    target = SceneAddress.self("emitter", "plane"),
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
                    Mesh(BuiltInMeshIds.CUBE, material = MaterialRef.Inline(MaterialSpec(colors = mapOf("Tint" to Color(0.2f, 0.4f, 0.9f, 1f))))),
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
                planeNode.enabled = false
                val disabledChildDraws = VfxDrawList()
                runtime.collect(disabledChildDraws, Matrix4f())
                assertTrue(disabledChildDraws.meshes.isEmpty())
                assertTrue(disabledChildDraws.quads.isNotEmpty()) // sub-emitter still draws

                // Re-enabling plane and removing Mesh hides meshes; disabling emitter hides all draws.
                planeNode.enabled = true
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
