package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.common.events.Event
import ru.hollowhorizon.hollowengine.common.events.factory.post
import ru.hollowhorizon.hollowengine.common.models.SceneModelIndex
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngineOrNull
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import java.util.UUID
import kotlin.reflect.KClass

/** A read-only view of the current attachment, including components without a generated schema. */
interface ComponentHandle {
    val owner: ComponentOwner
    val id: UUID
    val type: KClass<*>
    fun snapshot(): Any
}

sealed interface ComponentChange {
    data object Added : ComponentChange
    data object Removed : ComponentChange
    data object Replaced : ComponentChange
    data class Enabled(val value: Boolean) : ComponentChange
    data class Properties(val paths: Set<SchemaPath>) : ComponentChange
}

sealed interface SceneChangedEvent : Event {
    val owner: ComponentOwner
    val scene get() = owner.scene
    val replicate: Boolean

    class Hierarchy(override val owner: ComponentOwner, override val replicate: Boolean) : SceneChangedEvent

    class Activity(override val owner: SceneObject, override val replicate: Boolean) : SceneChangedEvent

    class Transform(override val owner: SceneObject, override val replicate: Boolean = true) : SceneChangedEvent

    class Component(
        override val owner: ComponentOwner,
        val id: UUID,
        val change: ComponentChange,
        override val replicate: Boolean,
    ) : SceneChangedEvent

    /** Prefab removal overrides can change even when no component is attached. */
    class RemovedDefaults(override val owner: ComponentOwner, val ids: Set<UUID>) : SceneChangedEvent {
        override val replicate = true
    }
}

internal fun SceneObject.activityChanged(replicate: Boolean) {
    scene.onChanged.post { SceneChangedEvent.Activity(this, replicate) }
}

internal fun ComponentOwner.hierarchyChanged(replicate: Boolean) {
    scene.onChanged.post { SceneChangedEvent.Hierarchy(this, replicate) }
}

/** Publish authored changes to pose caches. Animation writes use the pose engine's own version. */
internal fun SceneObject.applyAuthoredPose(pose: TrsTransformF, replicate: Boolean = true) = writePose(pose, replicate) {
    if (isImported && scene.context.runsLifecycles) {
        if (pose.hasSamePoseAs(baseTransform())) scene.extensionOrNull<SceneModelIndex>()?.resetPlacement(this)
        else scene.extension(::SceneModelIndex).place(this, pose)
    }
}

internal fun SceneObject.applySourcePose(pose: TrsTransformF) = writePose(pose, replicate = false) {
    scene.extensionOrNull<SceneModelIndex>()?.resetPlacement(this)
}

private inline fun SceneObject.writePose(pose: TrsTransformF, replicate: Boolean, updatePlacement: () -> Unit) {
    val changed = !localTransform.hasSamePoseAs(pose) || !restPose().hasSamePoseAs(pose)
    updatePlacement()
    if (!changed) return
    SceneConstraintSolver.restore(this)
    scene.poseEngineOrNull?.forgetRestPose(this)
    localTransform.set(pose)
    scene.onChanged.post { SceneChangedEvent.Transform(this, replicate) }
}

internal inline fun ComponentOwner.removedDefaultsChanged(ids: () -> Set<UUID>) {
    scene.onChanged.post { SceneChangedEvent.RemovedDefaults(this, ids()) }
}
