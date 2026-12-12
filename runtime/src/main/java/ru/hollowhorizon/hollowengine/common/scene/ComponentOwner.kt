package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import java.util.UUID
import kotlin.reflect.KClass

interface ComponentOwner {
    val scene: Scene
    val isActive: Boolean
    val isRemoved: Boolean
    val components: Map<UUID, Any>
    fun component(id: UUID): Any?
    fun attach(
        value: Any,
        id: UUID = UUID.randomUUID(),
        enabled: Boolean = true,
        persistent: Boolean = true,
    ): UUID
    fun setComponent(id: UUID, value: Any, persist: Boolean = true)
    fun componentEnabled(id: UUID): Boolean
    fun setComponentEnabled(id: UUID, enabled: Boolean, persist: Boolean = true)
    fun detach(id: UUID): Boolean
}

inline fun <reified T : Component> ComponentOwner.addComponent(
    id: UUID = UUID.randomUUID(),
    enabled: Boolean = true,
    configure: T.() -> Unit = {},
): T {
    val descriptor = requireNotNull(ComponentDescriptorRegistry.descriptorOrNull(T::class)) {
        "Unregistered component ${T::class}"
    }
    val instance = descriptor.create() as T
    instance.configure()
    attach(instance, id, enabled)
    return instance
}

inline fun <reified T : Any> ComponentOwner.componentsOfType(): List<T> =
    components.values.filterIsInstance<T>()

inline fun <reified T : Any> ComponentOwner.componentOfType(includeDisabled: Boolean = false): T? {
    for ((id, value) in components) {
        if (value is T && (includeDisabled || componentEnabled(id))) return value
    }
    return null
}

inline fun <reified T : Any> ComponentOwner.hasEnabledComponent(): Boolean = componentOfType<T>() != null

fun ComponentOwner.setUniqueComponent(value: Any, enabled: Boolean = true): UUID {
    val type = value::class
    val existing = components.entries.firstOrNull { (_, current) -> current::class == type }
    if (existing != null) {
        setComponent(existing.key, value)
        if (componentEnabled(existing.key) != enabled) setComponentEnabled(existing.key, enabled)
        return existing.key
    }
    return attach(value, enabled = enabled)
}

fun ComponentOwner.removeComponentOfType(type: KClass<*>): Boolean {
    var removed = false
    for ((id, value) in components.entries.toList()) {
        if (value::class == type && detach(id)) removed = true
    }
    return removed
}

inline fun <reified T : Any> ComponentOwner.removeComponentOfType(): Boolean = removeComponentOfType(T::class)

/** Used by the editor, loading, and direct attachment to validate the same owner constraint. */
fun ComponentOwner.accepts(value: Any, persistent: Boolean = true): Boolean =
    ComponentRules.of(value.javaClass).acceptsOwner(this) &&
        (!persistent || ComponentDescriptorRegistry.descriptorOrNull(value::class) != null)

/** Whether the editor's "Add component" menu may offer [descriptor] on this owner. */
fun ComponentOwner.canOfferInEditor(descriptor: ComponentDescriptor<*>): Boolean {
    val rules = descriptor.rules
    if (!rules.acceptsOwner(this)) return false
    if (rules.isUnique && components.values.any { it::class == descriptor.value }) return false
    return rules.requires.all { required -> components.values.any { required.java.isInstance(it) } }
}

internal fun ComponentOwner.isComponentPersistent(id: UUID): Boolean = when (this) {
    is Scene -> isComponentPersistent(id)
    is SceneObject -> isComponentPersistent(id)
    else -> true
}

internal fun ComponentOwner.persistedComponent(id: UUID): Any? = when (this) {
    is Scene -> persistedComponent(id)
    is SceneObject -> persistedComponent(id)
    else -> component(id)
}

internal fun ComponentOwner.persistedComponentEnabled(id: UUID): Boolean = when (this) {
    is Scene -> persistedComponentEnabled(id)
    is SceneObject -> persistedComponentEnabled(id)
    else -> componentEnabled(id)
}

internal fun ComponentOwner.persistedComponents(): Map<UUID, Any> = when (this) {
    is Scene -> persistedComponents()
    is SceneObject -> persistedComponents()
    else -> components
}

internal fun ComponentOwner.componentLifecycle(id: UUID): ComponentLifecycle? = when (this) {
    is Scene -> componentLifecycle(id)
    is SceneObject -> componentLifecycle(id)
    else -> null
}
