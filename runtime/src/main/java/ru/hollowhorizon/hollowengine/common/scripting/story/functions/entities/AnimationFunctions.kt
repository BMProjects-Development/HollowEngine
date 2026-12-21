package ru.hollowhorizon.hollowengine.common.scripting.story.functions.entities

import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.common.animation.AnimationHandle
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorAnimation

/** Starts the same clip as [play] and returns immediately. */
fun Entity.startAnimation(
    @EditorAnimation animation: String,
    fadeIn: Double = 0.2,
    fadeOut: Double = 0.2,
    speed: Double = 1.0,
): AnimationHandle? = play(animation, fadeIn = fadeIn, fadeOut = fadeOut, speed = speed)
