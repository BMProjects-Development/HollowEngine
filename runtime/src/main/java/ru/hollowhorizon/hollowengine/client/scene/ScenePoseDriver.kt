package ru.hollowhorizon.hollowengine.client.scene

import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.models.internal.ModelSceneInstance
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.models.internal.v2.RigGroundingState
import ru.hollowhorizon.hollowengine.client.models.internal.v2.setMeshStretchScale
import ru.hollowhorizon.hollowengine.common.models.IkChain
import ru.hollowhorizon.hollowengine.common.scene.pose.NodePoseDriver
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.pose.ScenePoseModel
import ru.hollowhorizon.hollowengine.client.models.internal.Model as AssetModel

/**
 * Client-side [ScenePoseModel] registered by a [ClientModelMount] into its scene's
 * [ru.hollowhorizon.hollowengine.common.scene.pose.ScenePoseEngine].
 */
internal class ClientModelPoseModel(
    val mount: ClientModelMount,
) : ScenePoseModel {
    private val grounding = RigGroundingState()
    private var preparedModel: AssetModel? = null

    override val root: SceneObject get() = mount.sceneRoot
    override val isMounted: Boolean get() = mount.isMounted

    override fun prepareInstance(): ModelSceneInstance? {
        if (!mount.isMounted) return null
        mount.ensureReady()
        mount.sceneRoot.ensureModelsReady()
        for (node in mount.scenePoseNodes.values) node.setMeshStretchScale(null)
        preparedModel = mount.model
        return mount.sceneInstance
    }

    override fun prepareDefaultAnimator(driver: NodePoseDriver) {
        mount.syncBindings()
        if (mount.activeAnimator() == null) {
            driver.animator.configure(HollowModelManager.animatorOf(mount.location))
        }
    }

    override fun isSettledValid(): Boolean = mount.isMounted && preparedModel === mount.flow.value

    override fun onSettledTransformChanged() {
        if (!mount.isMounted) return
        mount.sceneInstance.invalidateConstraints()
        mount.sceneInstance.applyAuthoredConstraints()
        mount.markPosed()
    }

    override fun applyRigConstraints(instance: ModelSceneInstance, context: AnimatorEvaluationContext) {
        instance.applyRigConstraints(context, grounding) { node, scale -> node.setMeshStretchScale(scale) }
    }

    override fun hasActiveIk(instance: ModelSceneInstance): Boolean = mount.scenePoseNodes.values.any { node ->
        node.isActive && node.components.any { (id, c) -> c is IkChain && node.componentEnabled(id) }
    }

    override fun onPosed() {
        mount.markPosed()
    }
}

/** Convenience entry point for updating a standalone [ClientModelMount] in previews and tests. */
internal fun NodePoseDriver.update(
    mount: ClientModelMount,
    context: AnimatorEvaluationContext,
    frame: Long = TickHandler.renderFrame,
) {
    if (!mount.isMounted) return
    update(mount.sceneRoot, context, frame, mount.poseModel)
}
