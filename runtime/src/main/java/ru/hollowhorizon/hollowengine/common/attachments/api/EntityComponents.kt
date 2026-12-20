package ru.hollowhorizon.hollowengine.common.attachments.api

import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.common.scene.*

val Entity.scene: Scene get() = AttachmentRegistry.attachments(this).scene
val Entity.sceneOrNull: Scene? get() = AttachmentRegistry.attachmentsOrNull(this)?.sceneOrNull

/** Scene-only types belong to the entity. Dual-purpose components default to the model root. */
infix fun Entity.set(component: Any) {
    val owner = if (ComponentRules.of(component.javaClass).acceptsType(SceneObject::class)) sceneObject else scene
    owner.setUniqueComponent(component)
}

inline fun <reified T : Any> Entity.componentOrNull(): T? {
    return sceneObjectOrNull?.componentOfType<T>() ?: sceneOrNull?.componentOfType<T>()
}

inline fun <reified T : Any> Entity.removeComponent(): Boolean {
    return sceneObjectOrNull?.removeComponentOfType<T>() == true || sceneOrNull?.removeComponentOfType<T>() == true
}

