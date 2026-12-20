package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import java.util.UUID

/** Only bindings declared on the original placement root participate in the legacy upgrade. */
internal fun SceneObject.placementOwner(tag: CompoundTag, isScene: Boolean = false): ComponentOwner {
    if (isScene) return requireSceneOwner()
    if (parent != null) return this
    return if (tag.formerlyOnRoot()) scene else this
}

internal fun CompoundTag.formerlyOnRoot(): Boolean {
    val type = ResourceLocation.tryParse(getString("type")) ?: return false
    return ComponentRegistry.ofOrNull(type)?.rules?.formerlyOnRoot == true
}

internal val PrefabOp.SetComponent.targetsScene: Boolean
    get() = isScene || path.isEmpty() && component.formerlyOnRoot()

internal fun SceneObject.requireSceneOwner(): Scene {
    require(parent == null) { "A scene component cannot be mounted on a child node" }
    return scene
}

internal fun ComponentOwner.bindingOwner(id: UUID): ComponentOwner {
    if (this !is SceneObject || parent != null || component(id) != null) return this
    val value = scene.component(id) ?: scene.createDefaultComponent(id)?.data ?: return this
    return if (ComponentRules.of(value.javaClass).formerlyOnRoot) scene else this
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
