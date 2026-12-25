package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.common.events.factory.EventSubscription
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngineOrNull

/** Coalesces authored pose writes between preview frames. Each mirror owns its own subscription. */
internal class PreviewPoseChanges : AutoCloseable {
    private val pending = linkedSetOf<SceneObject>()
    private var subscription: EventSubscription? = null
    private var configurationRevision = -1

    fun bind(document: HollowIdePrefabDocument) {
        close()
        configurationRevision = document.configurationRevision
        subscription = document.root.scene.onChanged.register { event ->
            if (event is SceneChangedEvent.Transform) pending += event.owner
        }
    }

    /** Return false when the mirror needs full reconciliation, e.g. after a source reload. */
    fun applyChanges(document: HollowIdePrefabDocument, mirror: SceneObject): Boolean {
        if (document.configurationRevision != configurationRevision || pending.isEmpty()) return false
        for (source in pending) {
            if (source.isRemoved) return false
            val path = document.root.selfAddressOf(source)?.path ?: return false
            val target = mirror.resolveRelative(path) ?: return false
            SceneConstraintSolver.restore(target)
            mirror.scene.poseEngineOrNull?.forgetRestPose(target)
            target.applyAuthoredPose(source.poseOverride() ?: target.baseTransform(), replicate = false)
        }
        pending.clear()
        return true
    }

    override fun close() {
        subscription?.close()
        subscription = null
        pending.clear()
    }
}
