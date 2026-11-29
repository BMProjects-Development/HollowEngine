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
fun SceneObject.calculateBounds(): Bounds3f? {
    val builder = BoundsBuilder()
    fun visit(node: SceneObject) {
        if (!node.isActive || !node.visibleInHierarchy) return
        for ((id, component) in node.components) {
            if (!node.componentEnabled(id)) continue
            if (component is Bounded) component.includeBounds(node, builder)
            val lifecycle = node.componentLifecycle(id)
            if (lifecycle !== component && lifecycle is Bounded) lifecycle.includeBounds(node, builder)
        }
        for (child in node.physicalChildren) visit(child)
    }
    visit(this)
    return builder.build()
}
