package ru.hollowhorizon.hollowengine.common.scene.pose

import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.extension
import ru.hollowhorizon.hollowengine.common.scene.extensionOrNull
import ru.hollowhorizon.hollowengine.common.scene.hasSamePoseAs
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import java.util.IdentityHashMap

/**
 * Per-scene transient runtime pose backup store (animation, [ru.hollowhorizon.hollowengine.common.scene.ChildOf] constraints, IK).
 *
 * Allocated lazily only on scenes that actually run transient posing so [ru.hollowhorizon.hollowengine.common.scene.SceneObject] itself stays focused strictly
 * on spatial transform, hierarchy, and components.
 */
internal class ScenePoseLayer : AutoCloseable {
    private val authoredBackups = IdentityHashMap<SceneObject, TrsTransformF>()

    fun backupOf(node: SceneObject): TrsTransformF? = authoredBackups[node]

    fun hasBackup(node: SceneObject): Boolean = node in authoredBackups

    fun ensureBackup(node: SceneObject) {
        if (node !in authoredBackups) {
            authoredBackups[node] = TrsTransformF().set(node.localTransform)
        }
    }

    fun takeBackup(node: SceneObject): TrsTransformF? = authoredBackups.remove(node)

    fun clearBackup(node: SceneObject) {
        authoredBackups.remove(node)
    }

    override fun close() {
        authoredBackups.clear()
    }
}

private fun SceneObject.poseLayerOrNull(): ScenePoseLayer? = scene.extensionOrNull()

/**
 * Authored local transform kept separate from transient runtime posing (animation, constraints, IK).
 * Mutate [SceneObject.localTransform] for authored edits; do not mutate the returned transform directly.
 */
val SceneObject.authoredLocalTransform: TrsTransformF
    get() = poseLayerOrNull()?.backupOf(this) ?: localTransform

internal val SceneObject.hasTransientPose: Boolean
    get() = poseLayerOrNull()?.hasBackup(this) == true

/** Captures the authored transform before an in-place transient pose write (animation, constraint, IK). */
internal fun SceneObject.ensureTransientPoseBackup() {
    scene.extension(::ScenePoseLayer).ensureBackup(this)
}

/** Writes a transient runtime pose without mutating [authoredLocalTransform] or bumping scene revisions. */
internal fun SceneObject.setTransientPose(value: TrsTransformF) {
    ensureTransientPoseBackup()
    if (!localTransform.hasSamePoseAs(value)) {
        copyLocalTransformSilent(value)
    }
}

/** Restores [localTransform] to [authoredLocalTransform] and clears the transient pose layer. */
internal fun SceneObject.clearTransientPose() {
    val authored = poseLayerOrNull()?.takeBackup(this) ?: return
    if (!localTransform.hasSamePoseAs(authored)) {
        copyLocalTransformSilent(authored)
    }
}

/** Resets [localTransform] to a rest/baseline transform without bumping scene revisions or keeping backups. */
internal fun SceneObject.setRuntimeTransform(value: TrsTransformF) {
    poseLayerOrNull()?.clearBackup(this)
    if (!localTransform.hasSamePoseAs(value)) {
        copyLocalTransformSilent(value)
    }
}
