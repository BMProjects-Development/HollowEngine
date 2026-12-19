package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import androidx.compose.runtime.mutableStateMapOf
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.common.events.factory.EventSubscription
import ru.hollowhorizon.hollowengine.common.models.SceneModelIndex
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngineOrNull
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF

/** Coalesces authored pose writes between preview frames. Each mirror owns its own subscription. */
internal class PreviewPoseChanges : AutoCloseable {
    private val pending = linkedSetOf<SceneObject>()
    private var subscription: EventSubscription? = null
    private var configurationRevision = -1
    private var placements = mutableMapOf<List<String>, TrsTransformF>()

    fun bind(document: HollowIdePrefabDocument, mirror: SceneObject, prefab: ScenePrefab) {
        close()
        val poses = mutableStateMapOf<List<String>, TrsTransformF>().apply { putAll(prefab.placements.poses) }
        placements = poses
        mirror.scene.extension(::SceneModelIndex).setPlacements { bone ->
            if (bone.isSynthetic || poses.isEmpty()) null else mirror.selfAddressOf(bone)?.let { poses[it.path] }
        }
        configurationRevision = document.configurationRevision
        subscription = document.root.scene.onChanged.register { event ->
            if (event is SceneChangedEvent.Transform) pending += event.owner
        }
    }

    /** Return false when the mirror needs full reconciliation, e.g. after a source reload. */
    fun applyChanges(document: HollowIdePrefabDocument, mirror: SceneObject): Boolean {
        if (document.configurationRevision != configurationRevision || pending.isEmpty()) return false
        val index = mirror.scene.extension(::SceneModelIndex)
        for (source in pending) {
            if (source.isRemoved) return false
            val path = document.root.selfAddressOf(source)?.path ?: return false
            val target = mirror.resolveRelative(path) ?: return false
            val pose = source.poseOverride()?.let { TrsTransformF().set(it) }
            if (pose == null) placements.remove(path) else placements[path] = pose
            index.get(target)?.placement = pose
            SceneConstraintSolver.restore(target)
            mirror.scene.poseEngineOrNull?.forgetRestPose(target)
            target.applyAuthoredPose(pose ?: target.baseTransform(), replicate = false)
        }
        pending.clear()
        return true
    }

    override fun close() {
        subscription?.close()
        subscription = null
        pending.clear()
        placements = mutableMapOf()
    }
}
