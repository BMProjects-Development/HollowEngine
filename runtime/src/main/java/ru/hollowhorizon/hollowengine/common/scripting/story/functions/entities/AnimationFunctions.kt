package ru.hollowhorizon.hollowengine.common.scripting.story.functions.entities

import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.common.animation.AnimationHandle
import ru.hollowhorizon.hollowengine.common.animation.AnimationPlayback

/**
 * Starts [animation] (an authored `.anim` asset) on this entity over its animator and returns the handle
 * that tracks it, or null when it could not be read.
 */
fun Entity.startAnimation(
    animation: String,
    fadeIn: Double = 0.2,
    fadeOut: Double = 0.2,
    speed: Double = 1.0,
): AnimationHandle? = AnimationPlayback.start(this, animation, fadeIn.toFloat(), fadeOut.toFloat(), speed.toFloat())

/**
 * Plays [animation] on this entity and waits until it finishes; returns true if it played through, false if it was
 * stopped, replaced or could not be read.
 */
suspend fun Entity.playAnimation(
    animation: String,
    fadeIn: Double = 0.2,
    fadeOut: Double = 0.2,
    speed: Double = 1.0,
    events: AnimationHandle.() -> Unit = {},
): Boolean {
    val handle = startAnimation(animation, fadeIn, fadeOut, speed) ?: return false
    handle.events()
    return handle.await()
}
