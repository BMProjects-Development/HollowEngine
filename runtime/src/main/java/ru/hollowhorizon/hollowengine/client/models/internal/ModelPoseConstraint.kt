package ru.hollowhorizon.hollowengine.client.models.internal

import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget

/** Authored constraints resolve after animation layers, before hierarchy matrices are published. */
fun interface ModelPoseConstraint {
    fun apply(target: PoseTarget)
}
