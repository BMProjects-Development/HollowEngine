package ru.hollowhorizon.hollowengine.common.models

import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import java.util.*

internal class ModelNodeBinding(
    val source: ModelNodeSource,
    var hasSyntheticGeometry: Boolean = false,
)

internal class SceneModelIndex : AutoCloseable {
    private val byNode = IdentityHashMap<SceneObject, ModelNodeBinding>()
    private val placements = IdentityHashMap<SceneObject, TrsTransformF>()

    fun get(node: SceneObject): ModelNodeBinding? = byNode[node]

    fun bind(node: SceneObject, source: ModelNodeSource) {
        byNode[node] = ModelNodeBinding(source)
    }

    fun placement(node: SceneObject): TrsTransformF? = placements[node]

    fun place(node: SceneObject, pose: TrsTransformF) {
        placements.getOrPut(node, ::TrsTransformF).set(pose)
    }

    fun resetPlacement(node: SceneObject) {
        placements.remove(node)
    }

    fun forget(node: SceneObject) {
        resetPlacement(node)
        unbind(node)
    }

    fun unbind(node: SceneObject) {
        byNode.remove(node)
    }

    override fun close() {
        placements.clear()
        byNode.clear()
    }
}

private fun SceneObject.modelBinding(): ModelNodeBinding? =
    if (isRemoved) null else scene.extensionOrNull<SceneModelIndex>()?.get(this)

val SceneObject.modelSource: ModelNodeSource? get() = modelBinding()?.source
val SceneObject.source: ModelNodeSource get() = checkNotNull(modelSource) { "Scene object '$name' has no model source" }
val SceneObject.poseIndex: Int get() = source.index
val SceneObject.poseName: String get() = source.name ?: "Node_$poseIndex"
val SceneObject.poseParent: SceneObject? get() = physicalParent?.takeIf { it.modelSource != null }
val SceneObject.restTransform: TrsTransformF
    get() = scene.extensionOrNull<SceneModelIndex>()?.placement(this) ?: baseTransformOrNull() ?: localTransform

/** Model animation offsets start at the instance placement. The source pose remains the reset default. */
internal fun SceneObject.modelRestPose(): TrsTransformF? {
    val index = scene.extensionOrNull<SceneModelIndex>() ?: return null
    if (index.get(this) == null) return null
    return index.placement(this) ?: baseTransform()
}

val SceneObject.acceptsPose: Boolean
    get() {
        val binding = modelBinding() ?: return false
        if (!isActive) return false
        if (!isSynthetic || binding.hasSyntheticGeometry) return true
        return children.isEmpty() || children.any { it.isActive }
    }

internal fun SceneObject.setModelSource(source: ModelNodeSource) {
    checkAttached()
    require(source.restTransform !== localTransform) { "The rest transform must not alias the scene object's pose" }
    scene.extension(::SceneModelIndex).bind(this, source)
    localTransform.set(restTransform)
}

internal fun SceneObject.clearModelSource() {
    val target = restTransform
    if (!localTransform.hasSamePoseAs(target)) localTransform.set(target)
    scene.extensionOrNull<SceneModelIndex>()?.unbind(this)
}

internal fun SceneObject.includeSyntheticGeometry() {
    checkNotNull(modelBinding()).hasSyntheticGeometry = true
}
