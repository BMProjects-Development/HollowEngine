package ru.hollowhorizon.hollowengine.common.scene.pose

import ru.hollowhorizon.hollowengine.common.scene.SceneObject

/**
 * One active animator runtime (`SceneAnimator` on the client, `ServerSceneAnimator` on the server) registered in a
 * [ScenePoseEngine] for the lifetime of its component activation.
 */
internal interface ScenePoseAnimator {
    val ownerNode: SceneObject

    fun resolveTargetNode(): SceneObject?
    fun prepareForPose(): SceneObject?
}