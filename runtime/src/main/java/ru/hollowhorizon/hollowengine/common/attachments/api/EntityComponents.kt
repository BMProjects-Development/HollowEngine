package ru.hollowhorizon.hollowengine.common.attachments.api

import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.common.scene.*

val Entity.scene: Scene get() = sceneOrNull ?: sceneObject.scene
val Entity.sceneOrNull: Scene? get() = AttachmentRegistry.attachmentsOrNull(this)?.sceneOrNull

/** Scene-only types belong to the entity. Dual-purpose components default to the model root. */
infix fun Entity.set(component: Any) {
    val root = sceneObject
    val owner = if (ComponentRules.of(component.javaClass).acceptsOwner(root)) root else root.scene
    owner.setUniqueComponent(component)
}

inline fun <reified T : Any> Entity.componentOrNull(): T? {
    return sceneObjectOrNull?.componentOfType<T>() ?: sceneOrNull?.componentOfType<T>()
}

inline fun <reified T : Any> Entity.removeComponent(): Boolean {
    return sceneObjectOrNull?.removeComponentOfType<T>() == true || sceneOrNull?.removeComponentOfType<T>() == true
}

