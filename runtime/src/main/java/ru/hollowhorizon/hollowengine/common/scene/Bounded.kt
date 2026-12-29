package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f
import ru.hollowhorizon.hollowengine.common.utils.math.BoundsBuilder

/** Implemented by components that occupy a known volume in their owning [SceneObject]'s space. */
interface Bounded {
    fun localBounds(): Bounds3f? = null

    fun includeBounds(owner: SceneObject, builder: BoundsBuilder) {
        val local = localBounds() ?: return
        builder.include(local, owner.worldTransform)
    }
}

/**
 * Computes the combined scene-space bounds of all active, visible [Bounded] components in this branch.
 */
fun SceneObject.calculateBounds(): Bounds3f? = calculateBounds(spatialScope)

internal fun SceneObject.calculateBounds(space: SceneScope?): Bounds3f? {
    val builder = BoundsBuilder()
    forEachBounded(space) { node, component -> component.includeBounds(node, builder) }
    return builder.build()
}

internal fun SceneObject.forEachBounded(space: SceneScope? = spatialScope, include: (SceneObject, Bounded) -> Unit) {
    fun visit(node: SceneObject) {
        if (!node.isActive || !node.isVisible || node.spatialScope !== space) return
        for ((id, component) in node.components) {
            if (!node.componentEnabled(id)) continue
            if (component is Bounded) include(node, component)
        }
        for (child in node.physicalChildren) visit(child)
    }
    if (space != null && childScope === space) physicalChildren.forEach(::visit) else visit(this)
}
