package ru.hollowhorizon.hollowengine.common.animation

import kotlinx.coroutines.test.runTest
import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.common.npcs.actions.*
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AuthoredAnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animator.*
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.playback.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.SceneAnimationSample
import ru.hollowhorizon.hollowengine.common.utils.math.*
import java.util.UUID
import kotlin.test.*

class SceneMotionTest {
    private val trajectory = SceneTrajectory()
    private fun track(
        end: Float = 1f, start: Float = 0f, axis: Int = 0, rotation: Boolean = false,
        address: SceneAddress = SceneAddress.scene(),
    ) = NodeAnimationTrack(
        target = address, property = if (rotation) NodeTrackProperty.ROTATION else NodeTrackProperty.POSITION,
        curves = listOf(TrackCurve(axis, keys = listOf(
            CurveKey(0f, start, CurveInterpolation.LINEAR), CurveKey(1f, end, CurveInterpolation.LINEAR),
        ))),
    )

    @Test
    fun expressionsIntegrateFromBothEndpointsAndRespectSceneData() {
        val frame = AnimatorEvaluationContext().apply { data = mapOf("speed" to 3f) }
        val trajectory = SceneTrajectory(evaluation = frame)
        val asset = AnimationAsset(nodes = listOf(track().copy(curves = listOf(TrackCurve(expression = "time * data.speed + 1")))))
        assertEquals(2.5, trajectory.sample(asset, 0.5f).offset.x, 1e-6)
        assertEquals(1.5, trajectory.between(asset, 0.25f, 0.75f).offset.x, 1e-6)
    }

    private val walk = AnimationAsset(nodes = listOf(track()))
    private fun placed(asset: AnimationAsset, placement: AnimationClipPlacement) =
        placement.bound(null, AuthoredAnimationClip(placement.clip, asset))

    private class Host : SceneContext {
        override val side = LogicalSide.SERVER
        var position = SceneWorldSpace(Vector3d(27_000_000.0, 70.0, 4.0))
        var limit = Double.POSITIVE_INFINITY
        var writes = 0
        override fun worldSpace() = position
        override val movement = SceneMovement { desired, collision ->
            writes++
            if (collision == SceneCollision.RESPECT) desired.position.x = minOf(limit, desired.position.x)
            position = desired
            position
        }
    }

    @Test
    fun nodeAndSceneTracksRoundTripAndOnlyTheNodeAffectsItsLocalPose() {
        val source = walk.copy(nodes = walk.nodes + track(5f, address = SceneAddress.self()))
        val clip = AnimationFormat.read(AnimationFormat.write(source))
        assertEquals(source.nodes, clip.nodes)
        val holder = SceneMotionPreview()
        Scene(SceneContext.SERVER, holder).use { scene ->
            val actor = scene.create("actor")
            val sample = AuthoredAnimationClip("test:move", clip)
            SceneAnimationSample(actor, sample, 1f).evaluate()
            assertEquals(5f, actor.localTransform.translation.x, 1e-5f)
            assertEquals(6f, actor.worldTransform.getTranslation().x, 1e-5f)
            SceneAnimationSample(actor, sample, 0.25f).evaluate()
            assertEquals(1.5f, actor.worldTransform.getTranslation().x, 1e-5f)
        }
        assertFailsWith<IllegalArgumentException> { track().copy(property = NodeTrackProperty.SCALE) }
    }

    @Test
    fun movementContinuesFromTheCollisionResultAndEvaluationNeverMovesAnEntity() {
        val host = Host()
        Scene(host).use { scene ->
            val actor = scene.create("body")
            val start = host.position.position.x
            SceneAnimationBinding.bind(actor, walk, emptyMap()).use { binding ->
                binding.evaluate(0.1f)
                binding.evaluate(0.2f)
                assertEquals(0, host.writes)
                host.limit = start + 0.125
                binding.advance(0.5f)
                assertEquals(host.limit, host.position.position.x)
                host.limit = Double.POSITIVE_INFINITY
                binding.advance(0.25f)
                assertEquals(start + 0.375, host.position.position.x, 1e-6)
                binding.evaluate(0f)
                assertEquals(2, host.writes)
            }
        }
    }

    @Test
    fun explicitStageCapturesItsBasisAndPreservesUnkeyedCoordinates() {
        val host = Host()
        val point = Vector3d(28_000_000.25, 77.0, 10.0)
        val basis = SceneMotionOrigin(SceneWorldSpace(point), SceneCollision.IGNORE)
        point.x = 0.0
        host.limit = 10.0
        Scene(host).use { scene ->
            SceneAnimationBinding.bind(scene.create("body"), walk, emptyMap()).use { binding ->
                binding.stageAt(basis)
                binding.advance(0.125f)
                assertEquals(Vector3d(28_000_000.375, 70.0, 4.0), host.position.position)
                assertEquals(0.125, basis.capture(host.position).position.x, 1e-7)
                assertFailsWith<IllegalStateException> { binding.stageAt(basis) }
            }
        }
    }

    @Test
    fun turnsAccumulateAtWrapAndReverseExactly() {
        val corner = walk.copy(nodes = walk.nodes + track(90f, axis = 1, rotation = true))
        val delta = trajectory.between(corner, 0f, 2f, AnimationPlayMode.Loop)
        assertEquals(1.0, delta.offset.x, 1e-5)
        assertEquals(-1.0, delta.offset.z, 1e-5)
        val backwards = trajectory.between(corner, 2f, 0f, AnimationPlayMode.Loop)
        assertEquals(0.0, delta.then(backwards).offset.length(), 1e-5)
        assertEquals(-2.5, trajectory.between(walk, 0f, -2.5f, AnimationPlayMode.Loop).offset.x, 1e-5)
        assertEquals(-0.5, trajectory.between(walk, 0.75f, 3.75f, AnimationPlayMode.PingPong).offset.x, 1e-5)
        assertEquals(0.0, trajectory.between(walk, 0f, 8f, AnimationPlayMode.PingPong).offset.length(), 1e-5)
    }

    @Test
    fun bodyYawUsesTheModelConvention() {
        for (yaw in listOf(-170f, 0f, 45f, 270f)) {
            val rotation = QuatF((180f - yaw).deg, Vec3f.Y_AXIS)
            assertEquals(yaw, bodyYaw(rotation, yaw + 2f), 1e-4f)
        }
        val host = Host()
        host.position = host.position.copy(rotation = QuatF(90f.deg, Vec3f.Y_AXIS))
        host.advance(trajectory.between(walk, 0f, 0.5f))
        assertEquals(3.5, host.position.position.z, 1e-5)
    }

    @Test
    fun authorMasksPositionAxesAndRotationAcrossNestedPlacements() {
        val source = AnimationAsset(nodes = listOf(
            track(4f).copy(curves = track(4f).curves + track(3f, axis = 1).curves + track(2f, axis = 2).curves),
            track(90f, axis = 1, rotation = true),
        ))
        fun nested(child: AnimationAsset, mask: BoneMask) = AnimationAsset(clips = listOf(
            placed(child, AnimationClipPlacement(clip = "nested", mask = mask))))
        val inner = nested(source, BoneMask(sceneX = false))
        val outer = nested(inner, BoneMask(sceneZ = false, sceneRotation = false))
        val route = outer.copy(nodes = listOf(track(12f)))
        val sample = trajectory.sample(route, 1f)
        assertEquals(Vector3d(12.0, 3.0, 0.0), sample.offset)
        assertEquals(3, sample.axes)
        assertFalse(sample.rotates)
        assertTrue(trajectory.sample(inner, 1f).rotates)
        val overlap = nested(walk, BoneMask.full()).copy(nodes = listOf(track(12f)))
        assertEquals(1.0, trajectory.sample(overlap, 1f).offset.x, 1e-5)
        assertEquals(13.0, trajectory.sample(overlap.copy(clips = listOf(placed(walk,
            overlap.clips.single().copy(blendMode = LayerBlendMode.Additive)))), 1f).offset.x, 1e-5)
        assertEquals(outer.clips.single().mask, AnimationFormat.read(AnimationFormat.write(outer)).clips.single().mask)
    }

    @Test
    fun nestedClipsRespectTimeMasksAndBlendDisplacementsInsteadOfOrigins() {
        val spec = AnimationClipPlacement(clip = "walk", start = 1f, length = 2f, trimIn = 0.25f, speed = 3f)
        fun play(vararg clips: AnimationClipPlacement) =
            trajectory.between(AnimationAsset(duration = 4f, clips = clips.toList()), 0f, 4f).offset.x
        assertEquals(6.0, play(placed(walk, spec)), 1e-5)
        assertEquals(0.75, play(placed(walk, spec.copy(playMode = AnimationPlayMode.Once))), 1e-5)
        assertEquals(0.0, play(placed(walk, spec.copy(mask = BoneMask.of("Arm")))))
        assertEquals(0.0, play(placed(walk, spec.copy(mask = BoneMask(includeScene = false)))))
        val far = AnimationAsset(nodes = listOf(track(101f, 100f)))
        val second = spec.copy(id = "next", start = 2f)
        assertEquals(9.0, play(placed(walk, spec), placed(far, second)), 1e-5)
        assertEquals(3.0, play(placed(walk, spec.copy(fadeIn = 2f))), 1e-5)
    }

    @Test
    fun extractedSceneKeysStillDriveTheOwner() {
        val extraction = ClipSelection(0f, 1f, mapOf(0 to mapOf(0 to setOf(0, 1))), emptyMap()).extract(walk, "step")
        val nested = placed(extraction.clip, extraction.placement)
        val parent = extraction.parent.copy(clips = listOf(nested))
        assertEquals(SceneAddress.scene(), extraction.clip.nodes.single().target)
        assertEquals(0.5, trajectory.between(parent, 0.1f, 0.6f).offset.x, 1e-6)
    }

    @Test
    fun onlyTheAnimatedRoleMovesDuringThePlayedInterval() {
        val id = UUID.randomUUID()
        val asset = AnimationAsset(nodes = listOf(track(address = SceneAddress.scene(id))))
        val stageHost = Host()
        val roleHost = Host()
        Scene(stageHost).use { stage ->
            Scene(roleHost).use { role ->
                val roles = mapOf(SceneAddress.external(id) to role.create("model"))
                SceneAnimationBinding.bind(stage.create("stage"), asset, roles).use { binding ->
                    assertEquals(0.5f, binding.advance(0.5f), 1e-6f)
                    assertEquals(27_000_000.5, roleHost.position.position.x, 1e-6)
                    assertEquals(0, stageHost.writes)
                }
            }
        }
    }

    @Test
    fun animatorRespectsMaskWeightAndTheLastStepOfAOneShot() {
        val name = "test:motion/stride.anim"
        AnimationAssets.put(name, walk)
        Scene(SceneContext.SERVER).use { scene ->
            val target = PoseTarget.forHierarchy(scene.create("body"))
            val spec = ClipAnimationLayerSpec(animation = name, weight = AnimationExpression("0.5"), fadeOut = 0f)
            fun run(layer: ClipAnimationLayerSpec): List<Double> {
                val animator = ModelAnimator().apply { add(ClipLayer(layer)) }
                return listOf(0f, 10f, 20f, 30f).map { ticks ->
                    val frame = SceneMotionFrame()
                    val context = AnimatorEvaluationContext().apply {
                        time = ticks
                        motionFrame = frame
                    }
                    animator.applyTo(target, context)
                    frame.motion.offset.x
                }
            }
            assertEquals(listOf(0.0, 0.25, 0.25, 0.0), run(spec))
            assertTrue(run(spec.copy(mask = BoneMask.of("arm"))).all { it == 0.0 })
        }
    }

    @Test
    fun authoredPlaybackReportsTheSameSpansForEventsAndMotionAcrossTurns() {
        val spans = mutableListOf<Triple<Float, Float, Boolean>>()
        val cursor = ClipCursor()
        fun step(by: Float, mode: AnimationPlayMode) = cursor.advance(walk, by, mode) { from, to, landed ->
            spans.add(Triple(from, to, landed))
        }
        assertEquals(0.25f, step(1.25f, AnimationPlayMode.Loop))
        assertEquals(listOf(Triple(0f, 1f, true), Triple(0f, 0.25f, true)), spans)
        cursor.seek(0.75f)
        spans.clear()
        assertEquals(0.5f, step(0.75f, AnimationPlayMode.PingPong))
        assertEquals(0.25f, step(0.75f, AnimationPlayMode.PingPong))
        assertEquals(listOf(Triple(0.75f, 1f, true), Triple(1f, 0.5f, false),
            Triple(0.5f, 0f, false), Triple(0f, 0.25f, false)), spans)
    }

    @Test
    fun gameClockSamplesEachSpanOnceAndDoesNotMoveAcrossAnEventJump() {
        val clock = AnchoredClock()
        val layer = ClipAnimationLayerSpec(animation = "step", startGameTime = 100L)
        Scene(SceneContext.SERVER).use { scene ->
            val target = PoseTarget.forHierarchy(scene.create("body"))
            fun sample(tick: Long, clip: ClipAnimationLayerSpec, asset: AnimationAsset = walk): Double {
                val context = AnimatorEvaluationContext().apply { gameTicks = tick }
                val played = PlayedMotion(asset, target, context)
                clock.advance(clip, asset, context, 1f, played)
                return played.delta.offset.x
            }
            assertEquals(0.0, sample(100, layer))
            assertEquals(0.25, sample(105, layer), 1e-6)
            assertEquals(0.0, sample(105, layer))
            val jumped = layer.copy(anchorGameTime = 105, anchorTime = 0.75f)
            assertEquals(0.05, sample(106, jumped), 1e-5)
            val loop = layer.copy(playMode = AnimationPlayMode.Loop)
            assertEquals(2.0, sample(146, loop), 1e-5)
        }
    }

    @Test
    fun pingPongClockAndReverseBlendClipsKeepTheDirectionOfTravel() {
        Scene(SceneContext.SERVER).use { scene ->
            val target = PoseTarget.forHierarchy(scene.create("body"))
            val clock = ClipPlayback()
            fun step(by: Float, reversed: Boolean): Double {
                clock.advance(1f, AnimationPlayMode.PingPong, 1f, by)
                val part = PlayedMotion(walk, target, AnimatorEvaluationContext())
                clock.collect(part, backwards = reversed)
                return part.delta.offset.x
            }
            assertEquals(0.75, step(1.25f, false), 1e-6)
            assertEquals(-0.25, step(0.25f, false), 1e-6)
            assertEquals(0.5, step(0.5f, true), 1e-6)
        }
    }

    @Test
    fun noMotionOnEmptyChannelsAndNoFallbackFromSceneToRoot() {
        val host = Host()
        Scene(host).use { scene ->
            val actor = scene.create("body")
            val empty = track().copy(curves = listOf(TrackCurve()))
            val clip = walk.copy(nodes = listOf(empty, track(15f, address = SceneAddress.self())))
            SceneAnimationBinding.bind(actor, clip, emptyMap()).use { binding ->
                binding.stageAt(SceneMotionOrigin(SceneWorldSpace.IDENTITY))
                binding.advance(0.5f)
                assertEquals(0, host.writes)
                assertEquals(7.5f, actor.localTransform.translation.x, 1e-5f)
            }
        }
    }

    @Test
    fun bindingClaimsBodyMotionButLeavesTheLookChannelIndependent() = runTest {
        val host = Host()
        Scene(host).use { scene ->
            val actions = NpcActionController(backgroundScope)
            scene.setExtension(actions)
            val delta = trajectory.between(walk, 0f, 1f)
            SceneAnimationBinding.bind(scene.create("body"), walk, emptyMap()).use {
                assertEquals(NpcActionPriority.CUTSCENE, actions.holder(NpcActionKeys.MOVEMENT))
                assertNull(actions.holder(NpcActionKeys.LOOK))
                assertTrue(scene.unclaimedMotion(delta).empty)
            }
            assertNull(actions.holder(NpcActionKeys.MOVEMENT))
            assertFalse(scene.unclaimedMotion(delta).empty)
        }
    }

    @Test
    fun extractingPlacementRotationKeepsTheWholeBranchInPlaceAndIsIdempotent() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val root = scene.create("item")
            val child = root.create("child")
            root.localTransform.setCompositionOf(Vec3f(1f, 2f, 3f), QuatF(90f.deg, Vec3f.Y_AXIS), Vec3f(2f, 2f, 2f))
            child.localTransform.set(TrsTransformF().translate(1f, 0f, 0f))
            val before = child.worldPosition()
            val turn = assertNotNull(root.extractPlacementRotation())
            val after = SceneWorldSpace(rotation = turn).toWorld(child.worldTransform.getTranslation())
            assertEquals(0.0, before.distance(after), 1e-5)
            assertNull(root.extractPlacementRotation())
            assertEquals(2f, root.localTransform.scale.x)
        }
    }

    @Test
    fun crossfadeIntegratesVelocityEvenWhenTheFrameEndsInsideTheOverlap() {
        val first = placed(walk, AnimationClipPlacement(clip = "walk", length = 2f))
        val second = placed(AnimationAsset(nodes = listOf(track(103f, 100f))),
            AnimationClipPlacement(clip = "fast", start = 1f, length = 2f))
        val asset = AnimationAsset(duration = 3f, clips = listOf(first, second))
        val seek = trajectory.between(asset, 0f, 1.5f)
        val ticks = (0 until 30).fold(SceneMotion.NONE) { result, tick ->
            result.then(trajectory.between(asset, tick / 20f, (tick + 1) / 20f))
        }
        assertEquals(1.6875, seek.offset.x, 1e-5)
        assertEquals(seek.offset.x, ticks.offset.x, 2e-5)
    }
}
