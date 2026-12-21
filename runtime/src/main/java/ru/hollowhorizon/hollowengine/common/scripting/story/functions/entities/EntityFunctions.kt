package ru.hollowhorizon.hollowengine.common.scripting.story.functions.entities

import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.common.animation.AnimationHandle
import ru.hollowhorizon.hollowengine.common.animation.AnimationPlayback
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorAnimation
import ru.hollowhorizon.hollowengine.common.entities.NpcEntity
import ru.hollowhorizon.hollowengine.common.models.AnimationPlayMode
import ru.hollowhorizon.hollowengine.common.npcs.actions.NpcAction
import ru.hollowhorizon.hollowengine.common.npcs.actions.NpcActionKeys

fun Entity.play(
    @EditorAnimation animation: String,
    playMode: AnimationPlayMode = AnimationPlayMode.Once,
    fadeIn: Double = 0.2,
    fadeOut: Double = 0.2,
    speed: Double = 1.0,
): AnimationHandle? = AnimationPlayback.start(this, animation, fadeIn.toFloat(), fadeOut.toFloat(), speed.toFloat(), playMode)

infix fun Entity.playOnce(@EditorAnimation animation: String) = play(animation)
infix fun Entity.playLooped(@EditorAnimation animation: String) = play(animation, playMode = AnimationPlayMode.Loop)
infix fun Entity.playClamped(@EditorAnimation animation: String) = play(animation, playMode = AnimationPlayMode.ClampForever)
infix fun Entity.playPingPong(@EditorAnimation animation: String) = play(animation, playMode = AnimationPlayMode.PingPong)

fun Entity.stopAnimation(@EditorAnimation animation: String, fadeOut: Double = 0.2) {
    AnimationPlayback.stop(this, animation, fadeOut.toFloat())
}

/** Waits for the clip to finish. Returns false if missing, stopped or replaced. */
suspend fun Entity.playAndWait(
    @EditorAnimation animation: String,
    fadeIn: Double = 0.2,
    fadeOut: Double = 0.2,
    speed: Double = 1.0,
    events: AnimationHandle.() -> Unit = {},
): Boolean {
    val handle = play(animation, fadeIn = fadeIn, fadeOut = fadeOut, speed = speed) ?: return false
    return try {
        handle.events()
        handle.await()
    } finally {
        if (handle.isPlaying) handle.stop(0f)
    }
}

fun NpcEntity.startAnimation(
    @EditorAnimation animation: String,
    fadeIn: Double = 0.2,
    fadeOut: Double = 0.2,
): NpcAction<Boolean> = actions.startConcurrent(NpcActionKeys.ANIMATION) {
    playAndWait(animation, fadeIn, fadeOut)
}

fun Entity.stopAllAnimations() {
    AnimationPlayback.clear(this)
}
