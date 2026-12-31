package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import kotlin.reflect.KClass

/** A boundary applies to descendants only. Scoped services are opt-in, even in a hosted scene. */
interface SceneScope {
    val sceneObject: SceneObject?

    fun <T : Any> extensionOrNull(type: KClass<T>): T? =
        if (type.java.isInstance(this)) type.java.cast(this) else null
}

/** A local coordinate system with its own rendering destination. */
interface LocalSceneScope : SceneScope

/** Templates retain their emitter's coordinates when released from simulation. */
val SceneObject.spatialScope: SceneScope?
    get() {
        var current = scope
        while (current is TemplateChildrenOwner) current = current.sceneObject?.scope
        return current
    }

internal val SceneObject.transformParent: SceneObject?
    get() = physicalParent?.takeUnless {
        it.childScope is LocalSceneScope || it.scene.context is ComponentDocument &&
            it.components.values.any { value -> value.hasComponentType<LocalSceneScope>() }
    }

/** A document has the scope declaration, but no service object. Use the owning node for spatial checks. */
internal fun SceneObject.enclosingBoundary(spatial: Boolean = false): SceneObject? {
    var current = parent
    while (current != null) {
        if (current.components.values.any { value ->
                value.hasComponentType<SceneScope>() && (!spatial || !value.hasComponentType<TemplateChildrenOwner>())
            }) return current
        current = current.parent
    }
    return null
}

internal val SceneObject.spatialBoundary: SceneObject?
    get() = if (scene.context is ComponentDocument) enclosingBoundary(spatial = true) else spatialScope?.sceneObject

/** Parent matrix in the same coordinate system as this node. */
val SceneObject.parentTransform
    get() = if (physicalParent == null) scene.transformParent?.matrix else transformParent?.worldTransform

/** Compose rotations along the same physical chain as worldTransform, without inheriting scale. */
internal val SceneObject.parentRotation: QuatF
    get() {
        val parent = transformParent ?: return parentTransform?.getRotation() ?: QuatF.IDENTITY
        return parent.parentRotation * parent.localTransform.rotation
    }

fun SceneObject.sharesSpaceWith(other: SceneObject): Boolean = spatialBoundary === other.spatialBoundary

/** When editing a viewport its children are top-level 3D objects. The widget itself is in UI space. */
internal inline fun SceneObject.forEachSpatialRoot(visit: (SceneObject) -> Unit) {
    if (childScope is LocalSceneScope) physicalChildren.forEach(visit) else visit(this)
}

internal fun SceneObject.refreshChildScopes(failures: SceneFailures) {
    val inherited = childScope ?: scope
    for (child in physicalChildren) child.inheritScope(inherited, failures)
}

internal fun SceneObject.inheritScope(next: SceneScope?, failures: SceneFailures) {
    if (scope === next) return
    fun change(node: SceneObject, inherited: SceneScope?) {
        val boundary = node.childScope
        if (boundary == null || boundary is TemplateChildrenOwner) {
            for (child in node.physicalChildren) change(child, boundary ?: inherited)
        }
        node.componentState?.refresh(failures, false)
        node.scope = inherited
    }
    change(this, next)
    markWorldTransformChanged()
}
