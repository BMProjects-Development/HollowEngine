package ru.hollowhorizon.hollowengine.common.animation

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.ModelSceneInstance
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelScene
import ru.hollowhorizon.hollowengine.client.models.internal.animator.*
import ru.hollowhorizon.hollowengine.common.npcs.actions.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.*
import ru.hollowhorizon.hollowengine.common.sounds.Sound
import ru.hollowhorizon.hollowengine.common.sounds.SoundPlayback
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.UUID
import kotlin.test.*

class SceneAnimationBindingTest {
    private val soundType = "test:binding_sound".rl
    private val types = TestComponentTypes()
    private val guard = SceneAddress.self("Guard")
    private val door = SceneAddress.self("Door")
    private val sound = UUID.randomUUID()
    private val wave = "test:bindings/wave.anim"
    private val curve = TrackCurve(keys = listOf(
        CurveKey(0f, 0f, CurveInterpolation.LINEAR), CurveKey(1f, 4f, CurveInterpolation.LINEAR),
    ))

    @BeforeTest
    fun setup() {
        types.registerConstraints()
        types.register(soundType, Sound::class, synced = true)
        AnimationAssets.put(wave, AnimationAsset(nodes = listOf(
            NodeAnimationTrack("Hand", NodeTrackProperty.POSITION, listOf(curve)),
        )))
    }

    @AfterTest
    fun cleanup() {
        types.close()
    }

    private fun gesture(role: SceneAddress = guard) = AnimationAsset(
        clips = listOf(AnimationClipPlacement(clip = wave, target = role, start = 0.25f, speed = 2f)),
    )

    @Test
    fun `a nested gesture and a door share a clock without taking movement or replacing an adjacent layer`() = runTest {
        Scene(SceneContext.SERVER_DATA).use { stageScene ->
            Scene(SceneContext.SERVER_DATA).use { npcScene ->
                Scene(SceneContext.SERVER_DATA).use { doorScene ->
                    val stage = stageScene.create("stage")
                    val actor = npcScene.create("NamedGuard")
                    val hand = actor.create("Hand")
                    val hinge = doorScene.create("hinge")
                    hinge.attach(Sound(playback = SoundPlayback(volume = 0.25f)), sound)
                    val controller = NpcActionController(backgroundScope)
                    npcScene.setExtension(controller)
                    val walking = controller.start(NpcActionKeys.MOVEMENT) { awaitCancellation() }
                    val inner = gesture().copy(properties = listOf(
                        PropertyAnimationTrack(door, sound, "playback.volume", listOf(curve)),
                    ))
                    val id = "test:bindings/full_cast.anim"
                    AnimationAssets.put(id, inner)
                    val outer = AnimationAsset(clips = listOf(AnimationClipPlacement(clip = id, start = 0.125f)))
                    val driver = actor.poseDriver()
                    var calls = 0
                    val neighbor = poseContributor(PosePriorities.PROCEDURAL) { _, context ->
                        assertEquals(0f, context.deltaTime)
                        calls++
                    }
                    driver.pipeline.register(neighbor, neighbor)
                    repeat(2) {
                        val before = calls
                        SceneAnimationBinding.bind(stage, outer, mapOf(guard to actor, door to hinge)).use { run ->
                            assertEquals(NpcActionPriority.CUTSCENE, controller.holder(NpcActionKeys.ANIMATION))
                            assertEquals(NpcActionPriority.SCRIPT, controller.holder(NpcActionKeys.MOVEMENT))
                            run.evaluate(0.625f)
                            assertEquals(2f, hand.localTransform.translation.x, 1e-4f)
                            assertEquals(2f, (hinge.component(sound) as Sound).playback.volume, 1e-4f)
                            assertEquals(before + 1, calls)
                            driver.pipeline.markDirty()
                            run.evaluate(0.625f)
                            assertEquals(2f, hand.localTransform.translation.x, 1e-4f)
                            assertEquals(listOf(actor), npcScene.children)
                            assertTrue(walking.isActive)
                        }
                        assertEquals(0f, hand.localTransform.translation.x, 1e-4f)
                        assertEquals(0.25f, (hinge.component(sound) as Sound).playback.volume, 1e-4f)
                        assertNull(controller.holder(NpcActionKeys.ANIMATION))
                    }
                    walking.cancel()
                }
            }
        }
    }

    @Test
    fun `closing a clip that hid its own animated hand releases the frozen pose`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val stage = scene.create("stage")
            val actor = scene.create("actor")
            val hand = actor.create("Hand")
            val hide = NodeAnimationTrack(property = NodeTrackProperty.ENABLED, target = guard.child("Hand"),
                curves = listOf(TrackCurve(keys = listOf(CurveKey(0f, 0f, CurveInterpolation.LINEAR)))))
            SceneAnimationBinding.bind(stage, gesture().copy(nodes = listOf(hide)), mapOf(guard to actor)).use {
                it.evaluate(0.5f)
                assertFalse(hand.enabled)
                it.evaluate(0.6f)
                assertEquals(2f, hand.localTransform.translation.x, 1e-4f)
            }
            assertTrue(hand.enabled)
            assertEquals(0f, hand.localTransform.translation.x)
        }
    }

    @Test
    fun `missing bone and conflicting roles fail before a story action can be preempted`() = runTest {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val stage = scene.create("stage")
            val actor = scene.create("guard")
            val controller = NpcActionController(backgroundScope)
            scene.setExtension(controller)
            val action = controller.start(NpcActionKeys.ANIMATION, NpcActionOwner(NpcActionPriority.STORY)) { awaitCancellation() }
            val missing = assertFailsWith<IllegalArgumentException> {
                SceneAnimationBinding.bind(stage, gesture(), mapOf(guard to actor))
            }
            assertContains(missing.message.orEmpty(), "Hand")
            val hand = actor.create("Hand")
            val conflict = gesture().copy(nodes = listOf(
                NodeAnimationTrack(property = NodeTrackProperty.POSITION, curves = listOf(curve), target = door.child("Hand")),
            ))
            assertFailsWith<IllegalArgumentException> {
                SceneAnimationBinding.bind(stage, conflict, mapOf(guard to actor, door to actor))
            }
            assertEquals(0f, hand.localTransform.translation.x)
            assertTrue(action.isActive)
            assertEquals(NpcActionPriority.STORY, controller.holder(NpcActionKeys.ANIMATION))
            action.cancel()
        }
    }

    @Test
    fun `preflight does not steal channels and an owner loss invalidates a prepared plan`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val stage = scene.create("stage")
            val actor = scene.create("actor")
            val hand = actor.create("Hand")
            val roles = mapOf(guard to actor)
            SceneAnimationBinding.bind(stage, gesture(), roles).use { active ->
                active.evaluate(0.5f)
                val next = SceneAnimationBinding.prepareStage(stage, gesture(), roles)
                assertFailsWith<IllegalArgumentException> { next.validateReplacement(null) }
                next.validateReplacement(active)
                assertTrue(active.isActive)
                assertEquals(2f, hand.localTransform.translation.x, 0.001f)
                active.evaluate(0.625f)
                assertEquals(3f, hand.localTransform.translation.x, 0.001f)
                hand.remove()
                assertFailsWith<IllegalArgumentException> { next.validateReplacement(active) }
            }
        }
    }

    @Test
    fun `preflight checks persistent references and overlapping temporary constraints before installation`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val stage = scene.create("stage")
            val a = stage.create("A")
            val b = stage.create("B")
            val id = a.attach(ChildOf(SceneAddress.external(UUID.randomUUID())))
            assertFailsWith<IllegalArgumentException> { SceneAnimationBinding.prepareStage(stage, AnimationAsset(), emptyMap()) }
            a.detach(id)
            fun constraint(from: String, to: String, start: Float, end: Float) = AnimationAttachment(
                SceneAddress.self(from), UUID.randomUUID(), encodeComponent(ChildOf(SceneAddress.self(to))),
                listOf(AnimationWindow(start, end)),
            )
            val first = constraint("A", "B", 0f, 0.4f)
            val second = constraint("B", "A", 0.6f, 1f)
            fun prepare(other: AnimationAttachment) = SceneAnimationBinding.prepareStage(stage,
                AnimationAsset(attachments = listOf(first, other)), emptyMap())
            prepare(second)
            val failure = assertFailsWith<IllegalArgumentException> { prepare(constraint("B", "A", 0.3f, 1f)) }
            assertContains(failure.message.orEmpty(), "Cyclic")
            val forward = "test:bindings/forward.anim"
            val reverse = "test:bindings/reverse.anim"
            AnimationAssets.put(forward, AnimationAsset(duration = 1f, attachments = listOf(first)))
            AnimationAssets.put(reverse, AnimationAsset(duration = 1f, attachments = listOf(second)))
            val clips = listOf(AnimationClipPlacement(clip = forward),
                AnimationClipPlacement(clip = reverse, row = 1))
            val nested = AnimationAsset(duration = 1f, clips = clips)
            SceneAnimationBinding.prepareStage(stage, nested, emptyMap())
            val overlapping = nested.copy(clips = listOf(clips[0], clips[1].copy(trimIn = 0.6f)))
            assertFailsWith<IllegalArgumentException> { SceneAnimationBinding.prepareStage(stage, overlapping, emptyMap()) }
            assertTrue(a.components.isEmpty())
            assertTrue(b.components.isEmpty())
        }
    }

    @Test
    fun `two roles share an actor on different channels and failed acquisitions leave no claims`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val stage = scene.create("stage")
            val actor = scene.create("actor")
            val hand = actor.create("Hand")
            val scale = NodeAnimationTrack(property = NodeTrackProperty.SCALE, curves = listOf(curve), target = door.child("Hand"))
            val asset = gesture().copy(nodes = listOf(scale))
            val roles = mapOf(guard to actor, door to actor)
            SceneAnimationBinding.bind(stage, asset, roles).use { binding ->
                binding.evaluate(0.625f)
                assertEquals(3f, hand.localTransform.translation.x, 1e-4f)
                assertEquals(2.5f, hand.localTransform.scale.x, 1e-4f)
                val extra = scale.copy(property = NodeTrackProperty.ROTATION)
                val overlap = AnimationAsset(nodes = listOf(extra, scale))
                assertFailsWith<IllegalArgumentException> { SceneAnimationBinding.bind(stage, overlap, roles) }
                SceneAnimationBinding.bind(stage, AnimationAsset(nodes = listOf(extra)), roles).close()
                assertTrue(binding.isActive)
            }
            assertEquals(0f, hand.localTransform.translation.x)
            assertEquals(1f, hand.localTransform.scale.x)
        }
    }

    @Test
    fun `preview cannot borrow a live target and samples only its own copy`() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            Scene(SceneContext.CLIENT_DATA).use { world ->
                val stage = scene.create("stage")
                val sample = stage.create("sample")
                val previewHand = sample.create("Hand")
                val actor = world.create("guard")
                val liveHand = actor.create("Hand")
                assertFailsWith<IllegalArgumentException> {
                    SceneAnimationBinding.preview(stage, gesture(), mapOf(guard to actor))
                }
                SceneAnimationBinding.preview(stage, gesture(), mapOf(guard to sample)).use {
                    it.evaluate(0.5f)
                    assertEquals(2f, previewHand.localTransform.translation.x, 1e-4f)
                    assertEquals(0f, liveHand.localTransform.translation.x)
                }
                assertEquals(0f, previewHand.localTransform.translation.x)
            }
        }
    }

    @Test
    fun `a model receives its own pose indices and resets after the binding closes`() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val stage = scene.create("stage")
            val actor = scene.create("actor")
            val definition = NodeDefinition(0, "Hand", mutableListOf(), TrsTransformF())
            val model = Model(0, listOf(ModelScene(listOf(definition))), emptySet())
            val instance = ModelSceneInstance.mount(actor, model)
            scene.poseEngine.registerModel(object : ScenePoseModel {
                override val root = actor
                override val isMounted = true
                override fun prepareInstance() = instance
            })
            val hand = instance.poseNodes.single()
            val clip = gesture().copy(nodes = listOf(
                NodeAnimationTrack(property = NodeTrackProperty.POSITION, curves = listOf(curve), target = guard),
            ))
            SceneAnimationBinding.bind(stage, clip, mapOf(guard to actor)).use {
                it.evaluate(0.625f)
                assertEquals(3f, hand.localTransform.translation.x, 1e-4f)
                assertEquals(2.5f, actor.localTransform.translation.x, 1e-4f)
                scene.create("neighbor")
            }
            assertEquals(0f, hand.localTransform.translation.x)
            assertEquals(0f, actor.localTransform.translation.x)
        }
    }

    @Test
    fun `a projected child of follows the gesture and stays out of saves`() {
        val world = TestSceneWorld()
        TestScenePrefab(ChildOf()).use { fixture ->
            Scene(world.context()).use { scene ->
                Scene(world.context()).use { other ->
                    val stage = scene.create("stage")
                    val prop = scene.create("prop")
                    prop.setSceneSource(fixture.source)
                    val initial = assertNotNull(SceneWorldData.write(prop))
                    val actor = other.create("guard")
                    actor.create("Hand")
                    val address = SceneAddress.external(world.register(actor))
                    val link = UUID.randomUUID()
                    val attachment = AnimationAttachment(door, link, encodeComponent(ChildOf(address.child("Hand"))))
                    val clip = gesture(address).copy(attachments = listOf(attachment))
                    SceneAnimationBinding.bind(stage, clip, mapOf(address to actor, door to prop)).use {
                        it.evaluate(0.5f)
                        assertEquals(2f, prop.localTransform.translation.x, 1e-4f)
                        assertEquals(initial, SceneWorldData.write(prop))
                        it.evaluate(0.625f)
                        assertEquals(3f, prop.localTransform.translation.x, 1e-4f)
                    }
                    assertNull(prop.component(link))
                    assertEquals(0f, prop.localTransform.translation.x)
                }
            }
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun `loss of a channel or an actor releases the whole cast and restores surviving targets`() = runTest {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val controller = NpcActionController(backgroundScope)
            scene.setExtension(controller)
            val stage = scene.create("stage")
            val actor = scene.create("guard")
            actor.create("Hand")
            val other = scene.create("door")
            val asset = gesture().copy(nodes = listOf(
                NodeAnimationTrack(property = NodeTrackProperty.POSITION, curves = listOf(curve), target = door),
            ))
            val roles = mapOf(guard to actor, door to other)
            val first = SceneAnimationBinding.bind(stage, asset, roles)
            first.evaluate(0.5f)
            controller.cancel(NpcActionKeys.ANIMATION)
            runCurrent()
            assertFalse(first.isActive)
            assertEquals(0f, other.localTransform.translation.x)
            val next = SceneAnimationBinding.bind(stage, asset, roles)
            next.evaluate(0.5f)
            actor.remove()
            assertFalse(next.isActive)
            assertNull(controller.holder(NpcActionKeys.ANIMATION))
            assertEquals(0f, other.localTransform.translation.x)
            next.close()
        }
    }

    @Test
    fun `a nested window and its property live only on the resolved external hand`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val stage = scene.create("stage")
            val wrongHand = stage.create("Hand")
            val actor = scene.create("actor")
            val hand = actor.create("Hand")
            val address = SceneAddress.external(UUID.randomUUID(), "Hand")
            val attachment = AnimationAttachment(SceneAddress.self(), sound,
                assertNotNull(SceneComponentData.encode(Sound(), true)), listOf(AnimationWindow(0.2f, 0.8f)))
            val clip = AnimationAsset(attachments = listOf(attachment), properties = listOf(
                PropertyAnimationTrack(null, sound, "playback.volume", listOf(curve)),
            ))
            val ref = "test:bindings/window.anim"
            AnimationAssets.put(ref, clip)
            val timeline = AnimationAsset(clips = listOf(AnimationClipPlacement(clip = ref, target = address)))
            assertFailsWith<IllegalArgumentException> { SceneAnimationBinding.bind(stage, timeline, emptyMap()) }
            val binding = SceneAnimationBinding.bind(stage, timeline, mapOf(address.copy(path = emptyList()) to actor))
            binding.use {
                it.evaluate(0.25f)
                assertEquals(1f, (hand.component(sound) as Sound).playback.volume)
                assertNull(wrongHand.component(sound))
                assertNull(actor.component(sound))
                it.evaluate(0.9f)
                assertNull(hand.component(sound))
                it.evaluate(0.5f)
                assertEquals(2f, (hand.component(sound) as Sound).playback.volume)
            }
            assertNull(hand.component(sound))
        }
    }
}
