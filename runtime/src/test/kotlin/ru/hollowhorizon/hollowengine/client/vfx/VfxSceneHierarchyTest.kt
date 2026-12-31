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
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.modelMeshesOrNull
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.evaluatePoses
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
    fun templateAnimationAndParticleChannelsComposeWithoutDuplicatingTheBranch() {
        TestComponentTypes().use { types ->
            types.register(Driver::class)
            Scene(ClientSceneContext()).use { scene ->
                val root = scene.create("host")
                val id = root.attach(VfxEmitterSpec(emission = VfxEmission(rate = VfxValue.ZERO, burst = 2)))
                val pivot = root.create("pivot")
                val scale = DriverProperty(pivot.addressOf(pivot), DriverTransform.SCALE, 0)
                val driverId = pivot.attach(Driver(scale, "time + 1"))
                pivot.attach(ParticleAppearance(
                    particle = VfxAppearance(size = VfxVec3Value.all(0.5f),
                        color = VfxColorValue.Solid(Color(0.75f, 0.5f, 1f, 1f))),
                    uv = VfxUvRect(0.25f, 0f, 0.75f, 1f),
                ))
                val mesh = pivot.create("mesh")
                mesh.localTransform.set(TrsTransformF().translate(1f, 0f, 0f))
                mesh.attach(Mesh(BuiltInMeshIds.CUBE))
                val runtime = assertNotNull(scene.vfxEffects)
                scene.evaluatePoses { AnimatorEvaluationContext().apply { driverTime = 3f } }
                runtime.update(0.05f)
                val emitter = runtime.emitters.single()
                val stream = emitter.meshBranches.single().instances(Matrix4f(), Matrix4f(), 0)
                assertEquals(2, stream.count)
                assertEquals(2f, stream.transforms[12] - emitter.particles.positionX[0], 0.001f)
                assertContentEquals(floatArrayOf(0.75f, 0.5f, 1f, 1f), stream.colors.copyOfRange(4, 8))
                assertContentEquals(floatArrayOf(0.25f, 0f, 0.5f, 1f), stream.uv.copyOfRange(0, 4))
                assertEquals(1, pivot.children.size)
                val driver = assertIs<Driver>(pivot.component(driverId))
                assertTrue(driver.isActive)
                root.setComponentEnabled(id, false)
                assertFalse(driver.isActive)
                assertFalse(mesh.isActive)
                root.setComponentEnabled(id, true)
                assertTrue(driver.isActive)
            }
        }
    }

    @Test
    fun subEmittersWaitBetweenBurstsAndDrainAfterTheLastDeath() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("fireworks")
            root.attach(VfxEmitterSpec(
                emission = VfxEmission(rate = VfxValue.Const(5f), duration = 0.3f, loop = false),
                spawn = VfxSpawn(lifetime = VfxValue.Const(0.1f)),
            ))
            val burst = root.create("burst")
            burst.attach(VfxEmitterSpec(
                subEmission = VfxSubEmission(event = VfxParticleEvent.DEATH, count = VfxValue.ONE),
                spawn = VfxSpawn(lifetime = VfxValue.Const(0.5f)),
            ))
            burst.create("spark").attach(Mesh(BuiltInMeshIds.PLANE))
            val runtime = assertNotNull(scene.vfxEffects)
            runtime.update(0.05f)
            assertFalse(runtime.isFinished)
            repeat(8) { runtime.update(0.05f) }
            assertTrue(runtime.emitters.last().particles.count > 0)
            assertFalse(runtime.isFinished)
            repeat(12) { runtime.update(0.05f) }
            assertTrue(runtime.isFinished)
        }
    }

    @Test
    fun nestedMeshesShareOneSimulationAndInheritTheWholeAnimatedBranch() {
        TestComponentTypes().use { types ->
            types.register(Driver::class)
            Scene(ClientSceneContext()).use { scene ->
                val root = scene.create("host")
                val emitterNode = root.create("emitter")
                emitterNode.attach(VfxEmitterSpec(emission = VfxEmission(rate = VfxValue.ZERO, burst = 3)))
                val group = emitterNode.create("group")
                val child = group.create("child")
                group.attach(Mesh(BuiltInMeshIds.CUBE))
                child.attach(Mesh(BuiltInMeshIds.SPHERE))
                child.localTransform.set(TrsTransformF().translate(1f, 0f, 0f))
                val rotation = DriverProperty(root.addressOf(group), DriverTransform.ROTATION, 2)
                root.attach(Driver(rotation, "time * 90"))
                scene.evaluatePoses { AnimatorEvaluationContext().apply { driverTime = 1f } }
                val runtime = assertNotNull(scene.vfxEffects)
                runtime.update(0.05f)
                val emitter = runtime.emitters.single()
                assertEquals(2, emitter.meshBranches.size)
                val (body, part) = emitter.meshBranches.map { it.instances(Matrix4f(), Matrix4f(), 0) }
                assertEquals(3, part.count)
                repeat(part.count) {
                    val offset = it * 16
                    assertEquals(body.transforms[offset + 12], part.transforms[offset + 12], 0.001f)
                    assertEquals(body.transforms[offset + 13] + 1f, part.transforms[offset + 13], 0.001f)
                }
                group.enabled = false
                assertTrue(emitter.meshBranches.none { it.visible })
                assertEquals(3, emitter.particles.count)
            }
        }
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
            plane.attach(ParticleAppearance())
            plane.attach(Mesh(BuiltInMeshIds.PLANE))
            group.create("nested").attach(VfxEmitterSpec())
            assertFailsWith<IllegalArgumentException> { plane.attachLocal(ChildOf()) }
            assertTrue(ComponentHierarchy.allowsModelSource(plane))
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
    fun `standalone decals leave material color intact and ignore particle appearance`() {
        Scene(ClientSceneContext()).use { scene ->
            val surface = MaterialSpec(colors = mapOf("Tint" to Color(0.25f, 0.5f, 1f, 0.5f)))
            val stamp = scene.create("stamp").addComponent<Decal> {
                material = MaterialRef.Inline(surface)
                particle = VfxAppearance(size = VfxVec3Value.all(3f))
            }
            fun render() = RenderFrame(isPreview = true).also { scene.collectDraws(it, Matrix4f()) }
            val draw = assertNotNull(render().decalsOrNull()).draws.single()
            assertNull(draw.tint)
            assertEquals(surface, assertIs<MaterialRef.Inline>(draw.spec.material).material)
            assertEquals(1f, draw.placement.m00())
            stamp.material = MaterialRef.Resource("test:other.material")
            assertEquals(stamp.material, assertNotNull(render().decalsOrNull()).draws.single().spec.material)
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
            assertTrue(first.all { it.spec.width == 2f && it.tint != null })
            decal.particle = decal.particle.copy(color = VfxColorValue.Solid(Color(0.5f, 1f, 1f, 0.25f)))
            val edited = draws()
            assertEquals(3, edited.size)
            val tint = assertNotNull(edited.first().tint)
            assertEquals(0.5f, tint[0], 0.001f)
            assertEquals(0.25f, tint[3], 0.001f)

            root.setComponentEnabled(emitter, false)
            assertTrue(draws().isEmpty())
            root.detach(emitter)
            assertNull(draws().single().tint)
        }
    }

    @Test
    fun `standalone emitter and renderer on a plain SceneObject submit to the model bucket`() {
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
            planeNode.attach(ParticleAppearance(), id = VfxBranch.settingsId)
            planeNode.attach(Mesh(BuiltInMeshIds.PLANE), id = VfxBranch.meshId)

            val runtime = assertNotNull(scene.vfxEffects)
            runtime.update(0.2f)
            assertTrue(runtime.particleCount >= 5)

            val frame = RenderFrame(isPreview = true)
            scene.collectDraws(frame, Matrix4f())
            assertFalse(assertNotNull(frame.modelMeshesOrNull()).isEmpty)
            assertTrue(frame.vfxOrNull()?.isEmpty != false)
            assertSame(planeNode, runtime.emitters.single().meshBranches.single().owner)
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
            planeNode.attach(ParticleAppearance(), id = VfxBranch.settingsId)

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
            planeNode.attach(ParticleAppearance(), id = VfxBranch.settingsId)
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
                val planeId = planeNode.attach(ParticleAppearance())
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
                subPlane.attach(ParticleAppearance())
                subPlane.attach(Mesh(BuiltInMeshIds.PLANE))
                root.attach(
                    AnimatorComponent(
                        layers = listOf(ClipAnimationLayerSpec(id = "offset", animation = animId)),
                    ),
                )

                assertTrue(planeNode.isTemplate)
                assertFalse(planeNode.isActive)
                assertTrue(scene.activeBindings(ParticleAppearance::class).none { it.owner === planeNode })
                assertTrue(scene.activeBindings(VfxEmitterSpec::class).none { it.owner === subNode })

                val runtime = assertNotNull(scene.vfxEffects)
                runtime.update(0.1f)
                val emitter = assertNotNull(emitterNode.vfxEmitter())
                assertEquals(1, emitter.particles.count)
                assertEquals(2, runtime.emitters.size)
                assertEquals(2, runtime.emitters[1].particles.count)

                assertEquals(2, runtime.emitters.sumOf { it.meshBranches.size })
                assertEquals(3, runtime.emitters.sumOf { it.meshBranches.size * it.particles.count })

                // Animated child template transform affects rendered particle offsets.
                val animator = assertNotNull(root.sceneAnimatorComponent())
                animator.advance(AnimatorEvaluationContext().apply { time = 0f }, frame = 1L)
                animator.advance(AnimatorEvaluationContext().apply { time = 10f }, frame = 2L) // 0.5s -> x = 2.5
                assertEquals(2.5f, planeNode.localTransform.translation.x, 0.01f)
                val animated = emitter.meshBranches.single().instances(Matrix4f(), Matrix4f(), 0)
                assertEquals(2.5f + emitter.particles.positionX[0], animated.transforms[12], 0.001f)

                // Mesh edit & parametric ParticleAppearance edit keep emitter particles alive.
                val liveCountBeforeEdit = emitter.particles.count
                planeNode.setComponent(
                    meshId,
                    Mesh(BuiltInMeshIds.CUBE, material = MaterialRef.Inline(MaterialSpec(colors = mapOf("Tint" to Color(0.2f, 0.4f, 0.9f, 1f))))),
                )
                planeNode.setComponent(
                    planeId,
                    ParticleAppearance(facing = VfxFacing.CAMERA),
                )
                runtime.update(0.05f)
                assertEquals(liveCountBeforeEdit, emitter.particles.count)
                emitter.syncChildren()
                val edited = emitter.meshBranches.single().mesh
                assertEquals(BuiltInMeshIds.CUBE, edited.geometry?.id)
                assertEquals(Color(0.2f, 0.4f, 0.9f, 1f), assertIs<MaterialRef.Inline>(edited.material).material.colors["Tint"])

                // Disabling child plane hides only its draws while keeping emitter active.
                planeNode.enabled = false
                assertFalse(emitter.meshBranches.single().visible)
                assertTrue(runtime.emitters[1].meshBranches.single().visible)

                // Re-enabling plane and removing Mesh hides meshes; disabling emitter hides all draws.
                planeNode.enabled = true
                planeNode.detach(meshId)
                emitter.syncChildren()
                assertTrue(emitter.meshBranches.isEmpty())

                emitterNode.setComponentEnabled(emitterId, false)
                assertFalse(emitter.hasDraws)
            }
        } finally {
            AnimationAssets.put(animId, AnimationAsset())
        }
    }
}

class VfxEmitterLifecycleTest {
    private val handles = registerVfxDescriptorsForTest(Mesh::class.java)

    @AfterTest
    fun unregisterDescriptors() = handles.forEach(ExtensionHandle::close)

    @Test
    fun disabledLoopDoesNotKeepAFinitePlaybackAlive() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("host")
            root.attach(VfxEmitterSpec(emission = VfxEmission(rate = VfxValue.ZERO, duration = 0.1f, loop = false)))
            val child = root.create("loop")
            child.attach(VfxEmitterSpec(emission = VfxEmission(rate = VfxValue.ZERO, burst = 1)))
            val runtime = assertNotNull(scene.vfxEffects)
            runtime.update(0.2f)
            assertFalse(runtime.isFinished)
            child.enabled = false
            runtime.update(0f)
            assertTrue(runtime.isFinished)
        }
    }

    @Test
    fun gracefulStopIgnoresFrozenParticlesButWaitsForActiveOnes() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("host")
            val burst = VfxEmission(rate = VfxValue.ZERO, burst = 1)
            root.attach(VfxEmitterSpec(emission = burst, spawn = VfxSpawn(lifetime = VfxValue.Const(0.3f))))
            val child = root.create("loop")
            val id = child.attach(VfxEmitterSpec(emission = burst, spawn = VfxSpawn(lifetime = VfxValue.Const(5f))))
            val runtime = assertNotNull(scene.vfxEffects)
            runtime.update(0.05f)
            assertEquals(2, runtime.particleCount)
            child.setComponentEnabled(id, false)
            runtime.stop(immediate = false)
            assertFalse(runtime.isFinished)
            runtime.update(0.4f)
            assertTrue(runtime.isFinished)
        }
    }

    @Test
    fun pausedPreviewResamplesEditedAndReactivatedChannelsWithoutAdvancingTime() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("host")
            root.attach(VfxEmitterSpec(emission = VfxEmission(rate = VfxValue.ZERO, burst = 2)))
            val child = root.create("sprite")
            child.attach(Mesh(BuiltInMeshIds.PLANE))
            val id = child.attach(ParticleAppearance())
            val runtime = assertNotNull(scene.vfxEffects)
            runtime.update(0.05f)
            runtime.pause()
            val emitter = runtime.emitters.single()
            val age = emitter.particles.age[0]
            fun edit(color: Color) {
                child.setComponent(id, ParticleAppearance(particle = VfxAppearance(color = VfxColorValue.Solid(color))))
                runtime.repose()
            }
            fun sampled() = emitter.meshBranches.single().instances(Matrix4f(), Matrix4f(), 0).colors.copyOfRange(4, 8)
            edit(Color.RED)
            assertContentEquals(floatArrayOf(1f, 0f, 0f, 1f), sampled())
            child.enabled = false
            runtime.update(0f)
            edit(Color.BLUE)
            child.enabled = true
            runtime.update(0f)
            assertContentEquals(floatArrayOf(0f, 0f, 1f, 1f), sampled())
            assertEquals(age, emitter.particles.age[0])
            assertEquals(2, emitter.particles.count)
            assertFalse(runtime.isFinished)
            runtime.resume()
            runtime.update(0.05f)
            assertTrue(emitter.particles.age[0] > age)
        }
    }

    @Test
    fun onlyTheEmitterWithALitRendererSamplesWorldLight() {
        Scene(ClientSceneContext()).use { scene ->
            val host = scene.create("host")
            val emission = VfxEmission(rate = VfxValue.ZERO, burst = 3)
            host.attach(VfxEmitterSpec(emission = emission))
            host.create("unlit").attach(VfxTrailSpec())
            val nested = host.create("nested")
            nested.attach(VfxEmitterSpec(emission = emission))
            nested.create("lit").attach(Mesh(BuiltInMeshIds.PLANE))
            val runtime = assertNotNull(scene.vfxEffects)
            var samples = 0
            runtime.environment = object : VfxEnvironment by VfxEnvironment.EMPTY {
                override fun lightAt(x: Double, y: Double, z: Double): Int = ++samples
            }
            runtime.update(0.001f)
            assertEquals(6, runtime.particleCount)
            assertEquals(3, samples)
            nested.enabled = false
            runtime.update(0.001f)
            assertEquals(3, samples)
        }
    }

    @Test
    fun ribbonGraphAndActivationUpdateWorldLightingWithoutRespawning() {
        Scene(ClientSceneContext()).use { scene ->
            val host = scene.create("host")
            host.attach(VfxEmitterSpec(emission = VfxEmission(rate = VfxValue.ZERO, burst = 1)))
            val ribbon = host.create("trail")
            val id = ribbon.attach(VfxTrailSpec())
            val runtime = assertNotNull(scene.vfxEffects)
            runtime.update(0.05f)
            val particles = runtime.emitters.single().particles
            assertFalse(runtime.readsLight)
            ribbon.setComponent(id, VfxTrailSpec(material = MaterialSpec()))
            assertTrue(runtime.readsLight)
            ribbon.setComponentEnabled(id, false)
            assertFalse(runtime.readsLight)
            ribbon.setComponentEnabled(id, true)
            assertTrue(runtime.readsLight)
            ribbon.setComponent(id, VfxTrailSpec())
            assertFalse(runtime.readsLight)
            assertSame(particles, runtime.emitters.single().particles)
            assertEquals(1, particles.count)
        }
    }

    @Test
    fun changingTrailLengthKeepsLiveParticlesAndRebuildsTheirHistory() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("host")
            root.attach(VfxEmitterSpec(emission = VfxEmission(rate = VfxValue.ZERO, burst = 3, maxParticles = 3)))
            val trail = root.create("trail")
            val id = trail.attach(VfxTrailSpec(maxPoints = 2))
            val runtime = assertNotNull(scene.vfxEffects)
            runtime.update(0.05f)
            val particles = runtime.emitters.single().particles
            for (limit in listOf(16, 3)) {
                trail.setComponent(id, VfxTrailSpec(maxPoints = limit, minDistance = 0f))
                repeat(4) { runtime.update(0.05f) }
                val draws = VfxDrawList()
                runtime.collect(draws, Matrix4f())
                assertTrue(draws.ribbons.isNotEmpty())
                assertSame(particles, runtime.emitters.single().particles)
                assertEquals(3, particles.count)
            }
        }
    }

    @Test
    fun standaloneTrailDrainsAfterGracefulStop() {
        Scene(ClientSceneContext()).use { scene ->
            scene.create("trail").attach(VfxTrailSpec(lifetime = 0.1f))
            val runtime = assertNotNull(scene.vfxEffects)
            runtime.update(0.05f)
            runtime.stop(immediate = false)
            assertFalse(runtime.isFinished)
            repeat(4) { runtime.update(0.05f) }
            assertTrue(runtime.isFinished)
        }
    }

    @Test
    fun capacityEditWhileDisabledRebindsTheTemplateAndSubEmitter() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("host")
            val emission = VfxEmission(rate = VfxValue.ZERO, burst = 2, maxParticles = 2)
            val id = root.attach(VfxEmitterSpec(emission = emission))
            val sprite = root.create("sprite")
            sprite.attach(Mesh(BuiltInMeshIds.PLANE))
            sprite.attach(ParticleAppearance())
            root.create("child").attach(VfxEmitterSpec(
                subEmission = VfxSubEmission(event = VfxParticleEvent.SPAWN, count = VfxValue.ONE),
            ))
            val runtime = assertNotNull(scene.vfxEffects)
            runtime.update(0.05f)
            val emitter = runtime.emitters.first()
            assertEquals(2, emitter.particles.count)
            root.setComponentEnabled(id, false)
            root.setComponent(id, VfxEmitterSpec(emission = emission.copy(maxParticles = 5, burst = 5)))
            root.setComponentEnabled(id, true)
            runtime.update(0.05f)
            assertEquals(5, emitter.particles.count)
            assertEquals(5, runtime.emitters.last().particles.count)
            assertEquals(5, emitter.meshBranches.single().instances(Matrix4f(), Matrix4f(), 0).count)
        }
    }
}
