package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.common.ui.scene.UiHierarchy
import java.util.UUID
import kotlin.reflect.KClass

internal val KClass<*>.isOwnerType get() = ComponentOwner::class.java.isAssignableFrom(this.java)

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
    ): UUID
    /** Skip network replication for this attachment. Normal persistence and authoring rules still apply. */
    fun attachLocal(value: Any, id: UUID = UUID.randomUUID(), enabled: Boolean = true): UUID
    fun isLocal(id: UUID): Boolean
    fun setComponent(id: UUID, value: Any)
    fun componentEnabled(id: UUID): Boolean
    fun setComponentEnabled(id: UUID, enabled: Boolean)
    fun detach(id: UUID): Boolean

    /** Owner lookup stays local. Entering a scope replaces the scene's service provider. */
    fun <T : Any> extensionOrNull(type: KClass<T>): T? =
        if (type.isOwnerType) {
            if (type.java.isInstance(this)) type.java.cast(this) else null
        } else if (this is SceneObject && scope != null) scope?.extensionOrNull(type)
        else scene.extensionOrNull(type)
}

inline fun <reified T : Any> ComponentOwner.extensionOrNull(): T? = extensionOrNull(T::class)

inline fun <reified T : Component> ComponentOwner.addComponent(
    id: UUID = UUID.randomUUID(),
    enabled: Boolean = true,
    configure: T.() -> Unit = {},
): T {
    val type = requireNotNull(ComponentRegistry.ofOrNull(T::class)) {
        "Unregistered component ${T::class}"
    }
    val instance = type.create(scene.context.side.takeIf { scene.context.runsLifecycles }) as T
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
    val type = ComponentRegistry.canonicalType(value.componentClass.kotlin)
    val existing = components.entries.firstOrNull { (_, current) -> ComponentRegistry.canonicalType(current.componentClass.kotlin) == type }
    if (existing != null) {
        setComponent(existing.key, value)
        if (componentEnabled(existing.key) != enabled) setComponentEnabled(existing.key, enabled)
        return existing.key
    }
    return attach(value, enabled = enabled)
}

fun ComponentOwner.removeComponentOfType(type: KClass<*>): Boolean {
    val canonical = ComponentRegistry.canonicalType(type)
    var removed = false
    for ((id, value) in components.entries.toList()) {
        if (ComponentRegistry.canonicalType(value::class) == canonical && detach(id)) removed = true
    }
    return removed
}

inline fun <reified T : Any> ComponentOwner.removeComponentOfType(): Boolean = removeComponentOfType(T::class)

/** Used by the editor, loading, and direct attachment to validate the same owner constraint. */
fun ComponentOwner.accepts(value: Any): Boolean = attachmentProblem(value, local = false) == null

internal fun ComponentOwner.attachmentProblem(
    value: Any, local: Boolean, replacing: UUID? = (value as? Component)?.idOn(this),
): String? {
    val type = value.componentClass
    if (!ComponentRules.of(type).acceptsOwner(this) || !local && ComponentRegistry.typeOf(value) == null)
        return "Component ${type.simpleName} is unavailable on this owner"
    ComponentHierarchy.attachmentProblem(this, type, replacing, value as? SceneScope)?.let { return it }
    if (scene.extensionOrNull<ComponentLoad>() == null) {
        if (value is ComponentValidation) return value.configurationProblem(this)
        if (value is ComponentConfig) return value.configurationProblem(this)
    }
    return null
}

internal fun ComponentConfig.configurationProblem(owner: ComponentOwner): String? = when {
    isType<ChildOf>() -> ChildOf.targetProblem(owner, refAddress("target"))
    owner is SceneObject -> UiHierarchy.configurationProblem(owner, this)
    else -> null
}

/** Whether the editor's "Add component" menu may offer [type] on this owner. */
fun ComponentOwner.canOfferInEditor(type: ComponentType<*>): Boolean {
    val rules = type.rules
    if (!rules.acceptsOwner(this)) return false
    return ComponentHierarchy.attachmentProblem(this, type.type.java) == null
}
