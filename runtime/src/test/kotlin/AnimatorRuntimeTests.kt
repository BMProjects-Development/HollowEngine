import ru.hollowhorizon.hollowengine.common.animation.AnimationFormat
import ru.hollowhorizon.hollowengine.common.animation.evaluateChannels

import ru.hollowhorizon.hollowengine.client.models.renderModelNode
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.models.bedrock.BedrockContext
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationData
import ru.hollowhorizon.hollowengine.client.models.internal.animations.interpolations.Interpolator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.*
import ru.hollowhorizon.hollowengine.client.models.internal.v2.definition
import ru.hollowhorizon.hollowengine.api.schema.ComponentCodec
import ru.hollowhorizon.hollowengine.client.ui.inspector.ComponentLabels
import ru.hollowhorizon.hollowengine.common.attachments.components.HideVanillaEntityModelComponent
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.ComponentRegistry
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.componentOfType
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.animation.AnimationPlayback.rootAnimator
import java.util.UUID
import kotlin.math.floor
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class AnimatorRuntimeTests {
    private val animatorId = "hollowengine:animator".rl
    private val hideVanillaModelId = "hollowengine:hide_vanilla_entity_model".rl

    @AfterEach
    fun cleanup() {
        ComponentRegistry.unregister(animatorId)
        ComponentRegistry.unregister(hideVanillaModelId)
    }

    @Test
    fun rootPlaybackResolvesExplicitTargetAndSkipsMissingTargets() {
        registerAnimatorDescriptor()
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("root")
            val child = root.create("child")
            root.attach(AnimatorComponent().apply { target = child })
            child.remove()
            val animator = AnimatorComponent().apply { target = root }
            root.attach(animator)
            assertSame(animator, root.rootAnimator())
        }
    }

    @Test
    fun `once playback clamps and marks ended`() {
        val state = ClipPlayback()

        val sampleTime = state.advance(
            duration = 1f,
            playMode = AnimationPlayMode.Once,
            speed = 1f,
            deltaTime = 2f,
        )

        assertEquals(1f, sampleTime)
        assertEquals(1f, state.time)
        assertTrue(state.ended)
        assertEquals(1f, state.advance(1f, AnimationPlayMode.Once, 1f, 1f))
    }

    @Test
    fun `loop playback wraps without ending`() {
        val state = ClipPlayback()

        val sampleTime = state.advance(
            duration = 1f,
            playMode = AnimationPlayMode.Loop,
            speed = 1f,
            deltaTime = 1.25f,
        )

        assertEquals(0.25f, sampleTime)
        assertEquals(0.25f, state.time)
        assertFalse(state.ended)
    }

    @Test
    fun `clamp forever holds final frame without ending`() {
        val state = ClipPlayback()

        val sampleTime = state.advance(
            duration = 1f,
            playMode = AnimationPlayMode.ClampForever,
            speed = 1f,
            deltaTime = 2f,
        )

        assertEquals(1f, sampleTime)
        assertEquals(1f, state.time)
        assertFalse(state.ended)
    }

    @Test
    fun `ping pong reflects time and toggles direction`() {
        val state = ClipPlayback()

        val sampleTime = state.advance(
            duration = 1f,
            playMode = AnimationPlayMode.PingPong,
            speed = 1f,
            deltaTime = 1.25f,
        )

        assertEquals(0.75f, sampleTime)
        assertEquals(0.75f, state.time)
        assertTrue(state.reversed)
        assertFalse(state.ended)
    }

    @Test
    fun `ping pong folds a step spanning several passes`() {
        val state = ClipPlayback()

        assertEquals(0.75f, state.advance(1f, AnimationPlayMode.PingPong, 1f, 5.25f), 0.0001f)
        assertTrue(state.reversed)

        assertEquals(0.75f, state.advance(1f, AnimationPlayMode.PingPong, 1f, 3.5f), 0.0001f)
        assertFalse(state.reversed)
    }

    /**
     * The server and a client that first saw the clip late pose the same frame on the same tick, however
     * often each of them sampled it and however old the world is.
     */
    @Test
    fun `clip with a start time plays the game time elapsed since it`() {
        val start = 100_000_000L
        val playing = clip(id = "npc:wave", animation = "wave", playMode = AnimationPlayMode.Loop)
            .copy(startGameTime = start)
        val target = PoseTarget(emptyMap(), mapOf("wave" to waveAnimation()))
        val everyFrame = ModelAnimator().apply { configure(Animator(layers = listOf(playing))) }
        val lateJoiner = ModelAnimator().apply { configure(Animator(layers = listOf(playing))) }

        // Thirty ticks at sixty frames a second.
        repeat(91) { frame -> everyFrame.applyTo(target, clockAt(start, frame / 3f)) }
        lateJoiner.applyTo(target, clockAt(start, 30f))

        assertEquals(0.5f, everyFrame.layerTime(playing.id)!!, 0.0001f)
        assertEquals(0.5f, lateJoiner.layerTime(playing.id)!!, 0.0001f)
    }

    /** A client's clock runs behind the server's, so it can see a clip before the tick the clip starts on. */
    @Test
    fun `clip waits while its start is still ahead of the clock`() {
        val playing = clip(id = "npc:wave", animation = "wave", playMode = AnimationPlayMode.Loop)
            .copy(startGameTime = 100L)
        val target = PoseTarget(emptyMap(), mapOf("wave" to waveAnimation()))
        val animator = ModelAnimator().apply { configure(Animator(layers = listOf(playing))) }

        animator.applyTo(target, clockAt(90L, 0f))
        assertEquals(0f, animator.layerTime(playing.id)!!, 0.0001f)

        animator.applyTo(target, clockAt(100L, 5f))
        assertEquals(0.25f, animator.layerTime(playing.id)!!, 0.0001f)
    }

    @Test
    fun `a new start time restarts a clip with the same id`() {
        val first = clip(id = "npc:wave", animation = "wave", playMode = AnimationPlayMode.Loop)
            .copy(startGameTime = 0L)
        val target = PoseTarget(emptyMap(), mapOf("wave" to waveAnimation()))
        val animator = ModelAnimator().apply { configure(Animator(layers = listOf(first))) }
        animator.applyTo(target, clockAt(0L, 10f))

        animator.configure(Animator(layers = listOf(first.copy(fadeOut = 0.5f))))
        animator.applyTo(target, clockAt(0L, 10f))
        assertEquals(0.5f, animator.layerTime(first.id)!!, 0.0001f)

        animator.configure(Animator(layers = listOf(first.copy(startGameTime = 10L))))
        animator.applyTo(target, clockAt(0L, 10f))
        assertEquals(0f, animator.layerTime(first.id)!!, 0.0001f)
    }

    /** At this clock a float game time is eight ticks coarse, which would put the fade far off. */
    @Test
    fun `stop fade is measured exactly on an old world clock`() {
        val start = 100_000_000L
        val node = testNode()
        val target = PoseTarget(mapOf(node.definition.index to node), mapOf("wave" to waveAnimation()))
        val stopping = clip(id = "npc:wave", animation = "wave", playMode = AnimationPlayMode.Loop).copy(
            startGameTime = start,
            stopAtGameTime = start + 10,
            fadeOut = 0.5f,
            removeOnEnd = false,
        )
        val animator = ModelAnimator().apply { configure(Animator(layers = listOf(stopping))) }

        target.resetPose()
        animator.applyTo(target, clockAt(start + 10, 5f))

        assertEquals(0.5f, node.localTransform.translation.x, 0.0001f)
    }

    @Test
    fun `component helpers replace and remove layers by stable ids`() {
        val first = clip(id = "manual:idle", animation = "idle")
        val replacement = clip(id = "manual:idle", animation = "walk", priority = 2)
        val attack = clip(id = "manual:attack", animation = "attack")

        val animator = AnimatorComponent()
            .withLayer(first)
            .withLayer(attack)
            .withLayer(replacement)
            .withoutClip("attack")

        assertEquals(listOf<AnimatorLayerSpec>(replacement), animator.layers)
    }

    @Test
    fun `animator component roundtrips through scene serializers`() {
        registerAnimatorDescriptor()
        registerHideVanillaModelDescriptor()
        val expectedAnimator = AnimatorComponent(
            layers = listOf(
                clip(
                    id = "manual:wave",
                    animation = "wave",
                    priority = 7,
                    weight = AnimationExpression("weight_value"),
                    blendMode = LayerBlendMode.Additive,
                    playMode = AnimationPlayMode.PingPong,
                )
            ),
        )
        val hideId = UUID.randomUUID()
        val saved = Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("root")
            root.attach(expectedAnimator)
            scene.attach(HideVanillaEntityModelComponent(), id = hideId)
            ScenePrefab.branch(root, ComponentProjection.TRANSFER, includeScene = true)
        }

        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val restored = scene.create("root")
            PrefabOverrides.replace(restored, saved)
            val actualAnimator = assertNotNull(restored.componentOfType<AnimatorComponent>())
            assertEquals(expectedAnimator.animator, actualAnimator.animator)
            assertEquals(expectedAnimator.layers, actualAnimator.layers)
            assertIs<HideVanillaEntityModelComponent>(scene.component(hideId))
        }
    }

    @Test
    fun `standard player preset expressions evaluate through kotlite`() {
        val animator = StandardPlayerAnimatorPreset.create()
        val controller = animator.layers.filterIsInstance<AnimationControllerLayerSpec>().single()
        val clip = animator.layers.filterIsInstance<ClipAnimationLayerSpec>().single()
        val path = "/assets/" + clip.animation.replace(':', '/')
        val look = AnimationFormat.read(checkNotNull(javaClass.getResourceAsStream(path)).use { it.readBytes() })
        val evaluator = AnimatorExpressionEvaluator
        evaluator.prepareNow(animator)
        val context = animationContext(
            deltaTime = 0.05f,
            time = 10f,
            values = mapOf(
                "is_alive" to 1f,
                "is_sneaking" to 0f,
                "is_sprinting" to 1f,
                "is_on_ground" to 1f,
                "horizontal_speed" to 0.12f,
                "movement_animation_speed" to -1.2f,
                "velocity_y" to 0f,
                "head_body_y_delta" to 30f,
                "head_x_rotation" to -10f,
            ),
        )

        val runTransition = controller.transitions.single { it.to == "run" }
        val idleTransition = controller.transitions.single { it.to == "idle" }
        val walkState = controller.states.single { it.id == "walk" } as ClipStateSpec
        val runState = controller.states.single { it.id == "run" } as ClipStateSpec
        val tracks = look.evaluateChannels(0f, 0f, 1f, context).nodes.associateBy { it.node }
        fun offset(node: String) = tracks.getValue(node).valueAt(0f)

        assertTrue(evaluator.boolean(runTransition.condition, context))
        assertFalse(evaluator.boolean(idleTransition.condition, context))
        assertEquals(-1.2f / 1.43f, evaluator.float(walkState.speed, context), 0.0001f)
        assertEquals(-1.2f / 3.19f, evaluator.float(runState.speed, context), 0.0001f)
        assertEquals(6.5f, offset("Head").x, 0.0001f)
        assertEquals(-18.6f, offset("Head").y, 0.0001f)
        assertEquals(0f, offset("LeftEye").x, 0.0001f)
        assertEquals(0.0648f, offset("RightEye").x, 0.0001f)
        assertEquals(-0.01f, offset("LeftEye").y, 0.0001f)
    }

    @Test
    fun `negative loop speed samples animation backwards`() {
        val state = ClipPlayback()

        val sampleTime = state.advance(
            duration = 1f,
            playMode = AnimationPlayMode.Loop,
            speed = -1f,
            deltaTime = 0.25f,
        )

        assertEquals(0.75f, sampleTime)
        assertEquals(0.75f, state.time)
        assertFalse(state.ended)
    }

    @Test
    fun `layer fade in scales clip influence`() {
        val node = testNode()
        val animator = ModelAnimator()
        animator.configure(
            Animator(layers = listOf(clip(id = "manual:wave", animation = "wave").copy(fadeIn = 1f)))
        )

        animator.step(node, seconds = 0.5f)

        assertEquals(0.5f, node.localTransform.translation.x, 0.0001f)
    }

    @Test
    fun `configure updates clip spec without resetting playback`() {
        val node = testNode()
        val animator = ModelAnimator()
        val layer = clip(id = "manual:wave", animation = "wave", playMode = AnimationPlayMode.Loop)
        animator.configure(Animator(layers = listOf(layer)))
        animator.step(node, seconds = 0.5f)

        animator.configure(
            Animator(
                layers = listOf(
                    layer.copy(
                        weight = AnimationExpression("0.5"),
                        priority = 2,
                    )
                )
            )
        )

        assertEquals(0.5f, animator.layerTime(layer.id)!!, 0.0001f)
        animator.step(node, seconds = 0.25f)
        assertEquals(0.75f, animator.layerTime(layer.id)!!, 0.0001f)
        assertEquals(0.5f, node.localTransform.translation.x, 0.0001f)
    }

    @Test
    fun `configure updates controller spec without resetting its state time`() {
        val node = testNode()
        val animator = ModelAnimator()
        val layer = AnimationControllerLayerSpec(
            id = "controller:preview",
            states = listOf(ClipStateSpec(id = "wave", animation = "wave")),
            entryState = "wave",
        )
        animator.configure(Animator(layers = listOf(layer)))
        animator.step(node, seconds = 0.5f)

        animator.configure(
            Animator(layers = listOf(layer.copy(weight = AnimationExpression("0.5")))),
        )

        assertEquals(0.5f, animator.layerTime(layer.id)!!, 0.0001f)
        animator.step(node, seconds = 0.25f)
        assertEquals(0.75f, animator.layerTime(layer.id)!!, 0.0001f)
        assertEquals(0.5f, node.localTransform.translation.x, 0.0001f)
    }

    /** A one-shot layer keeps posing while it fades, and is gone once the fade is over. */
    @Test
    fun `once layer fades out after final frame`() {
        val node = testNode()
        val animator = ModelAnimator()
        animator.configure(
            Animator(layers = listOf(clip(id = "manual:wave", animation = "wave").copy(fadeOut = 0.5f)))
        )

        animator.step(node, seconds = 0.75f)
        animator.step(node, seconds = 0.5f)
        assertEquals(0.5f, node.localTransform.translation.x, 0.0001f)

        animator.step(node, seconds = 0.5f)
        assertTrue(animator.isEmpty)
    }
    
    @Test
    fun `stopping a clip fades it out instead of dropping it`() {
        clockTicks = 0f
        val node = testNode()
        val animator = ModelAnimator()
        val playing = clip(id = "npc:wave", animation = "wave", playMode = AnimationPlayMode.Loop)
        animator.configure(Animator(layers = listOf(playing)))
        animator.step(node, seconds = 0.5f)

        val stopping = playing.copy(
            fadeOut = 0.5f,
            stopAtGameTime = clockTicks.toLong(),
            removeOnEnd = false,
        )
        animator.configure(Animator(layers = listOf(stopping)))

        animator.step(node, seconds = 0f)
        assertEquals(1f, node.localTransform.translation.x, 0.0001f)

        animator.step(node, seconds = 0.25f)
        assertEquals(0.5f, node.localTransform.translation.x, 0.0001f)

        animator.step(node, seconds = 0.25f)
        assertTrue(animator.isEmpty)
    }

    /**
     * A state that clamps leaves its time pinned at the end of the clip. Coming back to it has to
     * start the clip over, or the second visit shows nothing but the final frame - and every exitTime
     * measured from that state fires the moment it is entered.
     */
    @Test
    fun `re-entering a state restarts its clip`() {
        val layer = AnimationControllerLayerSpec(
            id = "controller:crate",
            entryState = "closed",
            states = listOf(
                ClipStateSpec(id = "closed", animation = "wave"),
                ClipStateSpec(
                    id = "opening",
                    animation = "wave",
                    playMode = AnimationPlayMode.ClampForever,
                ),
            ),
            transitions = listOf(
                AnimationControllerTransitionSpec(from = "closed", to = "opening", condition = AnimationExpression("v.open > 0")),
                AnimationControllerTransitionSpec(from = "opening", to = "closed", condition = AnimationExpression("v.open <= 0")),
            ),
        )
        AnimatorExpressionEvaluator.prepareNow(Animator(layers = listOf(layer)))
        val controllerLayer = ControllerLayer(layer)
        val target = PoseTarget(emptyMap(), mapOf("wave" to waveAnimation()))

        fun step(open: Float, frames: Int) = repeat(frames) {
            controllerLayer.sample(target, animationContext(deltaTime = 0.25f, values = mapOf("open" to open)))
        }

        // Open, run the one-second clip past its end, then close again.
        step(open = 1f, frames = 8)
        assertEquals("opening", controllerLayer.controller.stateId)
        assertEquals(1f, controllerLayer.controller.stateTime, 0.0001f)
        step(open = 0f, frames = 2)
        assertEquals("closed", controllerLayer.controller.stateId)

        step(open = 1f, frames = 1)
        assertEquals("opening", controllerLayer.controller.stateId)
        assertEquals(0.25f, controllerLayer.controller.stateTime, 0.0001f, "the clip has to start over")
    }

    @Test
    fun `controller keeps current state when it is the highest priority matching transition`() {
        val layer = AnimationControllerLayerSpec(
            id = "controller:locomotion",
            entryState = "run",
            states = listOf(
                ClipStateSpec(id = "walk", animation = "walk"),
                ClipStateSpec(id = "run", animation = "run"),
            ),
            transitions = listOf(
                AnimationControllerTransitionSpec(
                    from = ANY_STATE,
                    to = "run",
                    condition = AnimationExpression("is_sprinting != 0.0 && horizontal_speed > 0.02"),
                    priority = 70,
                ),
                AnimationControllerTransitionSpec(
                    from = ANY_STATE,
                    to = "walk",
                    condition = AnimationExpression("horizontal_speed > 0.02"),
                    priority = 50,
                ),
            ),
        )

        val controllerLayer = ControllerLayer(layer)
        val target = PoseTarget(emptyMap(), emptyMap())
        val context = animationContext(
            time = 1f,
            values = mapOf("is_sprinting" to 1f, "horizontal_speed" to 0.5f),
        ).also { it.deltaTime = 0.05f }

        controllerLayer.sample(target, context)

        assertEquals("run", controllerLayer.controller.stateId)
    }

    @Test
    fun `animation expressions reuse compiled evaluator with changed context`() {
        val evaluator = AnimatorExpressionEvaluator
        val expression = AnimationExpression("horizontal_speed > 0.02 && is_sprinting != 0.0")
        evaluator.prepareNow(listOf(expression.source))

        assertTrue(
            evaluator.boolean(
                expression,
                animationContext(deltaTime = 0.05f, time = 1f, values = mapOf("horizontal_speed" to 0.12f, "is_sprinting" to 1f)),
            )
        )
        assertFalse(
            evaluator.boolean(
                expression,
                animationContext(deltaTime = 0.05f, time = 2f, values = mapOf("horizontal_speed" to 0.0f, "is_sprinting" to 1f)),
            )
        )
    }

    @Test
    fun `animation expressions can use game time for fade out`() {
        val evaluator = AnimatorExpressionEvaluator
        val expression = AnimationExpression("clamp(1 - (game_time - 10) / 40.0, 0, 1)")
        evaluator.prepareNow(listOf(expression.source))

        assertEquals(
            0.5f,
            evaluator.float(expression, animationContext(deltaTime = 0.05f, time = 1f, values = mapOf("game_time" to 30f))),
            0.0001f,
        )
    }

    @Test
    fun `server model metadata reads animation duration from gltf assets`() {
        val duration = ServerModelAnimationMetadata.animationDuration(StandardPlayerAnimatorPreset.MODEL, "walk")

        assertTrue(duration != null && duration > 0f)
    }

    @Test
    fun `pose translation channels apply as local deltas from base pose`() {
        val baseTransform = TrsTransformF().apply {
            translate(Vec3f(0f, 10f, 0f))
        }
        val node = renderModelNode(
            NodeDefinition(
                index = 0,
                name = "Bone",
                children = mutableListOf(),
                transform = baseTransform,
            ),
        )
        val pose = AnimationPose().apply {
            bone(0).translation = Vec3f(0f, 1f, 0f)
        }

        applyAnimationPose(
            pose = pose,
            target = PoseTarget(mapOf(0 to node), emptyMap()),
            blendMode = LayerBlendMode.Override,
            weight = 1f,
        )

        assertEquals(10f, node.definition.baseTransform.translation.y, 0.0001f)
        assertEquals(11f, node.localTransform.translation.y, 0.0001f)
    }

    @Test
    fun `AnimatorNbt roundtrip preserves layers and AnimatorComponent hides layers in inspector`() {
        val original = Animator(
            layers = listOf(
                ClipAnimationLayerSpec(
                    id = "main",
                    animation = "hollowengine:animations/wave.anim",
                    playMode = AnimationPlayMode.Loop,
                ),
            ),
            layout = mapOf(graphKey("main", "idle") to GraphPoint(12f, -4f)),
        )
        val restored = AnimatorNbt.read(AnimatorNbt.write(original))
        assertEquals(original, restored)

        val descriptor = ComponentCodec(AnimatorComponent::class.java).descriptor
        val layersIndex = (0 until descriptor.elementsCount).first { descriptor.getElementName(it) == "layers" }
        assertTrue(ComponentLabels.isHidden(descriptor, layersIndex))
    }

    @Test
    fun `activeAnimatorAssetFor resolves explicit animator on self and target nodes`() {
        registerAnimatorDescriptor()
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val root = scene.create("root")
            val selfTarget = root.create("self_model")
            selfTarget.attach(AnimatorComponent(animator = "test:self_ctrl.animator"))

            val externalHolder = root.create("holder")
            val remoteTarget = root.create("remote_model")
            externalHolder.attach(
                AnimatorComponent(
                    animator = "test:remote_ctrl.animator",
                    target = remoteTarget.address,
                ),
            )

            assertEquals("test:self_ctrl.animator".rl, root.activeAnimatorAssetFor(selfTarget))
            assertEquals("test:remote_ctrl.animator".rl, root.activeAnimatorAssetFor(remoteTarget))
        }
    }

    private fun clip(
        id: String,
        animation: String,
        priority: Int = 0,
        weight: AnimationExpression = AnimationExpression("1"),
        blendMode: LayerBlendMode = LayerBlendMode.Override,
        playMode: AnimationPlayMode = AnimationPlayMode.Once,
    ) = ClipAnimationLayerSpec(
        id = id,
        animation = animation,
        weight = weight,
        priority = priority,
        blendMode = blendMode,
        playMode = playMode,
    )

    private fun testNode(): SceneObject =
        renderModelNode(
            NodeDefinition(
                index = 0,
                name = "Bone",
                children = mutableListOf(),
                transform = TrsTransformF(),
            ),
        )

    private fun constantTranslationAnimation(): AnimationClip =
        AnimationClip(
            name = "wave",
            nodes = mapOf(
                0 to AnimationData(
                    translation = ConstantVec3fInterpolator(Vec3f(1f, 0f, 0f), 1f),
                    rotation = null,
                    scale = null,
                    weights = null,
                )
            ),
            duration = 1f,
        )

    private fun registerAnimatorDescriptor() {
        if (ComponentRegistry.ofOrNull(animatorId) != null) return
        ComponentRegistry.register(animatorId, AnimatorComponent::class)
    }

    private fun registerHideVanillaModelDescriptor() {
        if (ComponentRegistry.ofOrNull(hideVanillaModelId) != null) return
        ComponentRegistry.register(hideVanillaModelId, HideVanillaEntityModelComponent::class)
    }
}

private class ConstantVec3fInterpolator(
    private val value: Vec3f,
    override val duration: Float,
) : Interpolator<Vec3f> {
    override fun compute(time: Float, context: BedrockContext): Vec3f = value
}

/**
 * A context with the given values pinned. Names that would normally come off an entity fall back to
 * these, which is also how a model preview drives its animations without an entity in the world.
 */
private fun animationContext(
    deltaTime: Float = 0f,
    time: Float = 0f,
    values: Map<String, Float> = emptyMap(),
) = AnimatorEvaluationContext().also { context ->
    val clock = values["game_time"] ?: time
    context.deltaTime = deltaTime
    context.time = time
    context.gameTime = clock
    context.gameTicks = floor(clock).toLong()
    context.partialTick = clock - floor(clock)
    context.horizontalSpeed = values["horizontal_speed"] ?: 0f
    context.signedHorizontalSpeed = values["movement_animation_speed"] ?: 0f
    context.headBodyYawDelta = values["head_body_y_delta"] ?: 0f
    context.headPitch = values["head_x_rotation"] ?: 0f
    context.variables.putAll(values)
}

/**
 * Advances [node]'s pose by [seconds] of game time.
 *
 * Two calls because the animator takes its step from the clock rather than from a delta handed to it:
 * the first one only sets the clock, the second one is the frame being tested.
 */
private fun ModelAnimator.step(node: SceneObject, seconds: Float) {
    val target = PoseTarget(mapOf(node.definition.index to node), mapOf("wave" to waveAnimation()))
    target.resetPose()
    applyTo(target, animationContext(time = clockTicks))
    clockTicks += seconds * 20f
    target.resetPose()
    applyTo(target, animationContext(time = clockTicks))
}

private var clockTicks = 0f

/** A context [ticksAfter] ticks past [gameTick] on the level clock, split into whole ticks and a fraction. */
private fun clockAt(gameTick: Long, ticksAfter: Float) = AnimatorEvaluationContext().also { context ->
    val whole = floor(ticksAfter)
    context.gameTicks = gameTick + whole.toLong()
    context.partialTick = ticksAfter - whole
    context.gameTime = context.gameTicks.toFloat() + context.partialTick
}

private fun waveAnimation(): AnimationClip =
    AnimationClip(
        name = "wave",
        nodes = mapOf(
            0 to AnimationData(
                translation = ConstantVec3fInterpolator(Vec3f(1f, 0f, 0f), 1f),
                rotation = null,
                scale = null,
                weights = null,
            )
        ),
        duration = 1f,
    )
