package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.api.Registerable
import kotlin.reflect.KClass

/**
 * Allows attaching more than one instance of this component class to the same [ComponentOwner].
 * Without this annotation, at most one instance of the component class may exist on an owner.
 */
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class AllowMultiple

/** Restricts this component class to a root [SceneObject] (`parent == null`). */
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class RootOnly

/**
 * Requires the owning [ComponentOwner] or its [SceneContext] to provide all listed [capabilities].
 *
 * Capabilities assignable to [ComponentOwner] (for example [Scene], [SceneObject], [ComponentOwner])
 * are checked directly against the owner and default to `[SceneObject::class]` when omitted.
 * All other capabilities (such as `Entity`, `Player`, `BlockEntity`, `MinecraftServer`, or custom
 * interfaces) are resolved via [SceneContext.capability] when [SceneContext.enforcesCapabilities] is enabled.
 */
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class RequiresCapability(vararg val capabilities: KClass<*>)

/** Requires the listed component types to already exist on the same [ComponentOwner] in editor menus. */
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class Requires(vararg val components: KClass<*>)

/** Declarative attachment and editor-filtering rules resolved from a component class's annotations. */
data class ComponentRules(
    val ownerCapabilities: List<KClass<*>> = DEFAULT_OWNER_CAPABILITIES,
    val contextCapabilities: List<KClass<*>> = emptyList(),
    val allowMultiple: Boolean = false,
    val rootOnly: Boolean = false,
    val requires: List<KClass<*>> = emptyList(),
) {
    val isUnique: Boolean get() = !allowMultiple

    val targetsEntity: Boolean
        get() = contextCapabilities.any { Entity::class.java.isAssignableFrom(it.java) }

    fun matchesHostType(hostType: Class<*>): Boolean =
        contextCapabilities.all { it.java.isAssignableFrom(hostType) }

    fun acceptsOwner(candidate: ComponentOwner): Boolean {
        if (!ownerCapabilities.all { it.java.isInstance(candidate) }) return false
        if (rootOnly && (candidate !is SceneObject || candidate.parent != null)) return false
        if (contextCapabilities.isNotEmpty() && candidate.scene.context.enforcesCapabilities) {
            if (!contextCapabilities.all { candidate.scene.extensionOrNull(it) != null }) return false
        }
        return true
    }

    fun acceptsPrefabOwner(candidate: SceneObject?): Boolean {
        if (!ownerCapabilities.all { it.java.isAssignableFrom(SceneObject::class.java) }) return false
        if (rootOnly && candidate != null && candidate.parent != null) return false
        return true
    }

    companion object {
        private val DEFAULT_OWNER_CAPABILITIES: List<KClass<*>> = listOf(SceneObject::class)

        private val cache = object : ClassValue<ComponentRules>() {
            override fun computeValue(type: Class<*>): ComponentRules {
                val target = resolveAnnotatedClass(type)
                val declared = target.getAnnotation(RequiresCapability::class.java)?.capabilities?.toList().orEmpty()
                val (ownerCaps, contextCaps) = declared.partition {
                    ComponentOwner::class.java.isAssignableFrom(it.java)
                }
                return ComponentRules(
                    ownerCapabilities = ownerCaps.ifEmpty { DEFAULT_OWNER_CAPABILITIES },
                    contextCapabilities = contextCaps,
                    allowMultiple = target.isAnnotationPresent(AllowMultiple::class.java),
                    rootOnly = target.isAnnotationPresent(RootOnly::class.java),
                    requires = target.getAnnotation(Requires::class.java)?.components?.toList().orEmpty(),
                )
            }

            private fun resolveAnnotatedClass(type: Class<*>): Class<*> {
                if (!Component::class.java.isAssignableFrom(type) || type.isAnnotationPresent(Registerable::class.java)) {
                    return type
                }
                var current: Class<*>? = type.superclass
                while (current != null && current != Component::class.java && current != Any::class.java) {
                    if (current.isAnnotationPresent(Registerable::class.java)) return current
                    current = current.superclass
                }
                return type
            }
        }

        fun of(type: Class<*>): ComponentRules = cache.get(type)
    }
}
