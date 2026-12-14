package ru.hollowhorizon.hollowengine.api.schema

import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.resolveAddressFor
import kotlin.reflect.KMutableProperty1
import kotlin.reflect.KProperty1

open class ComponentProperty<C : ComponentSpec, T> internal constructor(
    protected val owner: C,
    private val property: KProperty1<C, T>,
) {
    val descriptor = owner.schema().property(property.name)
    val value: T get() = property.get(owner)
}

class MutableComponentProperty<C : ComponentSpec, T> internal constructor(
    owner: C,
    private val setter: KMutableProperty1<C, T>,
) : ComponentProperty<C, T>(owner, setter) {
    /** Notify local observers without queuing a network delta. Full snapshots still read the current value. */
    fun setLocal(value: T) {
        val access = owner as GeneratedAccess
        if (access.heBinding() == null) return setter.set(owner, value)
        val stored = when {
            owner is Component && value is SceneObject -> resolveAddressFor(owner, value)
            owner is Component && value is Component -> value.sceneObject?.let { resolveAddressFor(owner, it) }
            else -> value
        }
        access.setLocal(descriptor.index, stored)
    }
}

operator fun <C : ComponentSpec, T> C.get(property: KProperty1<C, T>) = ComponentProperty(this, property)

operator fun <C : ComponentSpec, T> C.get(property: KMutableProperty1<C, T>) = MutableComponentProperty(this, property)

fun <C : ComponentSpec> C.markChanged(property: KProperty1<C, *>) {
    val field = schema().property(property.name)
    (this as GeneratedAccess).heBinding()?.markChanged(field.index)
}
