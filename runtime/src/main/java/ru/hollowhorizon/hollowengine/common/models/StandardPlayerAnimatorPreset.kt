package ru.hollowhorizon.hollowengine.common.models

import ru.hollowhorizon.hollowengine.generated.Assets

object StandardPlayerAnimatorPreset {
    const val MODEL = Assets.Hollowengine.Models.Entity.PLAYER_MODEL_ID

    const val ID = "hollowengine:standard_player"

    private val loopedStates = setOf("idle", "walk", "run", "sneak", "levitation")
    private val clampedStates = setOf("death", "sit", "sleep", "lay")

    fun create(): Animator = Animator(
        layers = listOf(
            AnimationControllerLayerSpec(
                id = "standard_player:locomotion",
                states = listOf("death", "sneak", "run", "levitation", "walk", "idle").map(::stateFor),
                transitions = locomotionTransitions(),
                entryState = "idle",
                priority = 0,
                blendMode = LayerBlendMode.Override,
            ),
            ClipAnimationLayerSpec(
                id = "standard_player:look",
                animation = Assets.Hollowengine.Animations.PLAYER_LOOK_ID,
                playMode = AnimationPlayMode.Loop,
                priority = 20,
                blendMode = LayerBlendMode.Additive,
                mask = BoneMask.of("Head", "LeftEye", "RightEye"),
            ),
        )
    )

    private fun stateFor(animation: String): AnimationControllerStateSpec =
        ClipStateSpec(
            id = animation,
            animation = animation,
            playMode = when (animation) {
                in loopedStates -> AnimationPlayMode.Loop
                in clampedStates -> AnimationPlayMode.ClampForever
                else -> AnimationPlayMode.Once
            },
            speed = AnimationExpression(stateSpeedExpression(animation)),
        )

    /**
     * A gait plays as fast as its feet have to move to keep up with the ground: the entity's speed over the
     * speed a planted foot of the clip sweeps back at. Signed, so walking backward plays it backward.
     */
    private fun stateSpeedExpression(animation: String): String =
        when (animation) {
            "walk", "sneak" -> "movement_animation_speed / $WALK_GROUND_SPEED"
            "run" -> "movement_animation_speed / $RUN_GROUND_SPEED"
            else -> "1"
        }

    private const val WALK_GROUND_SPEED = 1.43
    private const val RUN_GROUND_SPEED = 3.19

    private fun locomotionTransitions(): List<AnimationControllerTransitionSpec> = listOf(
        transition("death", "death_progress > 0.0", priority = 100, duration = "0.1"),
        transition("sneak", "is_alive != 0.0 && is_sneaking != 0.0", priority = 80),
        transition("run", "is_alive != 0.0 && is_sprinting != 0.0 && horizontal_speed > 0.02", priority = 70),
        transition("levitation", "is_alive != 0.0 && is_on_ground == 0.0 && velocity_y > 0.05", priority = 60),
        transition("walk", "is_alive != 0.0 && horizontal_speed > 0.02", priority = 50),
        transition("idle", "is_alive != 0.0 && horizontal_speed <= 0.02", priority = 0),
    )

    private fun transition(
        to: String,
        condition: String,
        priority: Int,
        duration: String = "0.18",
    ) = AnimationControllerTransitionSpec(
        from = ANY_STATE,
        to = to,
        condition = AnimationExpression(condition),
        duration = AnimationExpression(duration),
        priority = priority,
    )
}
