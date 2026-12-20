package ru.hollowhorizon.hollowengine.common.scene

import java.util.UUID

internal fun SceneObject.componentOwner(isScene: Boolean): ComponentOwner =
    if (isScene) requireSceneOwner() else this

internal fun SceneObject.requireSceneOwner(): Scene {
    require(parent == null) { "A scene component cannot be mounted on a child node" }
    return scene
}

internal val ComponentOwner.storeOrNull: SceneComponentStore?
    get() = if (this is SceneObject) componentState else componentSet

internal fun ComponentOwner.detachInternal(id: UUID, recordDefaultRemoval: Boolean): Boolean {
    val value = component(id) ?: return false
    if (!componentSet.remove(id)) return false
    if (recordDefaultRemoval) {
        recordDefaultRemovalOnDetach(id)
        val type = ComponentRegistry.idFor(value::class)?.toString() ?: SceneComponentData.unknownTypeId(value)
        if (type != null) scene.extensionOrNull<SceneWorldState>()?.removed(this, id, type)
    }
    return true
}
