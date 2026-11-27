package ru.hollowhorizon.hollowengine.common.attachments.api

import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.common.scene.componentOfType
import ru.hollowhorizon.hollowengine.common.scene.removeComponentOfType
import ru.hollowhorizon.hollowengine.common.scene.setUniqueComponent

/**
 * Attaches [component] to this entity's root scene object, replacing any existing instance of that type.
 */
infix fun Entity.set(component: Any) {
    sceneObject.setUniqueComponent(component)
}

/** Reads an enabled component of type [T] from this entity's root scene object without creating a scene. */
inline fun <reified T : Any> Entity.componentOrNull(): T? = sceneObjectOrNull?.componentOfType<T>()

/** Removes any component of type [T] from this entity's root scene object. */
inline fun <reified T : Any> Entity.removeComponent(): Boolean = sceneObjectOrNull?.removeComponentOfType<T>() == true

