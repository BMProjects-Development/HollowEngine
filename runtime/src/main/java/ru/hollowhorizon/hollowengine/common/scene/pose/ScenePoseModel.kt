package ru.hollowhorizon.hollowengine.common.scene.pose

import ru.hollowhorizon.hollowengine.client.models.internal.ModelSceneInstance
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.v2.applyRigConstraintsToPose
import ru.hollowhorizon.hollowengine.common.models.IkChain
import ru.hollowhorizon.hollowengine.common.scene.SceneObject

/**
 * One mounted model registered in a [ScenePoseEngine] by its armature/mount lifecycle (`ClientModelMount` on the
 * client, `ServerModelArmature` on the server).
 */
internal interface ScenePoseModel {
    val root: SceneObject
    val isMounted: Boolean

    fun prepareInstance(): ModelSceneInstance?
    fun prepareDefaultAnimator(driver: NodePoseDriver) = Unit
    fun isSettledValid(): Boolean = true
    fun onSettledTransformChanged() = Unit

    fun applyRigConstraints(instance: ModelSceneInstance, context: AnimatorEvaluationContext) {
        applyRigConstraintsToPose(instance.poseNodes, context)
    }

    fun hasActiveIk(instance: ModelSceneInstance): Boolean = instance.poseNodes.any { node ->
        node.isActive && node.components.any { (id, c) -> c is IkChain && node.componentEnabled(id) }
    }

    fun onPosed() = Unit
}