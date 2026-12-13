package ru.hollowhorizon.hollowengine.common.scene

import java.util.UUID

class ComponentRef<T : Any> internal constructor(private val state: ComponentBinding) : ComponentHandle by state.entry {
    @Suppress("UNCHECKED_CAST")
    val live: T get() = state.input() as T

    @Suppress("UNCHECKED_CAST")
    fun edit(block: T.() -> Unit) = state.edit { block(it as T) }
}

inline fun <reified T : Any> ComponentOwner.componentRef(id: UUID): ComponentRef<T>? =
    referenceStore()?.reference(id, T::class.javaObjectType)

@PublishedApi
internal fun ComponentOwner.referenceStore(): SceneComponentStore? = when (this) {
    is SceneObject -> componentState
    is Scene -> componentSet
    else -> null
}

inline fun <reified T : Any> ComponentOwner.componentRefs(): List<ComponentRef<T>> =
    referenceStore()?.references(T::class.javaObjectType).orEmpty()

inline fun <reified T : Any> ComponentOwner.requireSingleComponent(): ComponentRef<T> =
    componentRefs<T>().single()
