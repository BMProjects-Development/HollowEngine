package ru.hollowhorizon.hollowengine.common.scene

import java.lang.annotation.Inherited
import kotlin.reflect.KClass

/** Validates the proposed configuration in the owner hierarchy before a live edit. */
internal interface ComponentValidation {
    fun configurationProblem(node: SceneObject): String? = null
    fun configurationProblem(scene: Scene): String? = null
    fun problemOn(owner: ComponentOwner): String? = when (owner) {
        is SceneObject -> configurationProblem(owner)
        is Scene -> configurationProblem(owner)
        else -> error("Unsupported component owner $owner")
    }
}

/**
 * Allows attaching more than one instance of this component class to the same [ComponentOwner].
 * Without this annotation, at most one instance of the component class may exist on an owner.
 */
@Inherited
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class AllowMultiple

/** Restricts this component class to a root [SceneObject] (`parent == null`). */
@Inherited
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class RootOnly

/** Former entity-root bindings are upgraded at asset boundaries, never on a child node. */
@Inherited
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
internal annotation class FormerlyOnRoot

/**
 * The owner itself provides its [ComponentOwner] types, defaulting to [SceneObject].
 * The nearest [SceneScope] supplies services for its descendants. Outside a scope
 * the scene host checks services when [SceneContext.enforcesExtensions] is enabled.
 */
@Inherited
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class RequiresExtension(vararg val extensions: KClass<*>)

/** Search the logical node tree. A [Scene] is a separate owner, not the parent of its roots. */
enum class ComponentSearch { SELF, PARENT, ANCESTORS, SELF_AND_ANCESTORS, SCOPE }

enum class ComponentMatch { ALL, ANY }

/**
 * Restricts descendant components to the listed types or their subtypes.
 * An empty list makes a leaf. A subclass can replace its inherited policy.
 */
@Inherited
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class AllowsChildren(vararg val components: KClass<*>)

/** The other declared components in the search range must satisfy this group. Groups are cumulative. */
@Repeatable
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class RequiresComponent(
    vararg val components: KClass<out Component>,
    val search: ComponentSearch = ComponentSearch.SELF,
    val match: ComponentMatch = ComponentMatch.ALL,
)

/** Reject the combination if the other components in the search range satisfy this group. */
@Repeatable
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class ExcludesComponent(
    vararg val components: KClass<out Component>,
    val search: ComponentSearch = ComponentSearch.SELF,
    val match: ComponentMatch = ComponentMatch.ANY,
)

data class ComponentCondition(
    val components: List<KClass<out Component>>,
    val search: ComponentSearch,
    val match: ComponentMatch,
    val excluded: Boolean,
) {
    init {
        require(components.isNotEmpty()) { "A component condition must name at least one type" }
    }
}

/** Declarative attachment and editor-filtering rules resolved from a component class's annotations. */
data class ComponentRules(
    val ownerTypes: List<KClass<*>> = DEFAULT_OWNER_TYPES,
    val extensions: List<KClass<*>> = emptyList(),
    val allowMultiple: Boolean = false,
    val rootOnly: Boolean = false,
    internal val formerlyOnRoot: Boolean = false,
    val conditions: List<ComponentCondition> = emptyList(),
    val allowedChildren: List<KClass<*>>? = null,
) {
    val isUnique: Boolean get() = !allowMultiple

    fun acceptsOwner(candidate: ComponentOwner): Boolean {
        if (!ownerTypes.all { candidate.extensionOrNull(it) != null }) return false
        if (rootOnly && (candidate !is SceneObject || candidate.parent != null)) return false
        val scope = (candidate as? SceneObject)?.scope
        return acceptsExtensions(candidate.scene, scope) ||
            scope != null && candidate.scene.extensionOrNull<ComponentLoad>() != null
    }

    internal fun acceptsExtensions(scene: Scene, scope: SceneScope?): Boolean =
        if (scope != null) extensions.all { scope.extensionOrNull(it) != null }
        else !scene.context.enforcesExtensions || extensions.all { scene.extensionOrNull(it) != null }

    fun acceptsPrefabOwner(candidate: SceneObject?): Boolean {
        if (!ownerTypes.all { it.java.isAssignableFrom(SceneObject::class.java) }) return false
        if (rootOnly && candidate != null && candidate.parent != null) return false
        return true
    }

    companion object {
        private val DEFAULT_OWNER_TYPES: List<KClass<*>> = listOf(SceneObject::class)

        private val cache = object : ClassValue<ComponentRules>() {
            override fun computeValue(type: Class<*>): ComponentRules {
                val declared = type.getAnnotation(RequiresExtension::class.java)?.extensions?.toList().orEmpty()
                val (owners, extensions) = declared.partition { it.isOwnerType }
                return ComponentRules(
                    ownerTypes = owners.ifEmpty { DEFAULT_OWNER_TYPES },
                    extensions = extensions,
                    allowMultiple = type.isAnnotationPresent(AllowMultiple::class.java),
                    formerlyOnRoot = type.isAnnotationPresent(FormerlyOnRoot::class.java),
                    rootOnly = type.isAnnotationPresent(RootOnly::class.java),
                    allowedChildren = type.getAnnotation(AllowsChildren::class.java)?.components?.toList(),
                    conditions = buildList {
                        var current: Class<*>? = type
                        while (current != null && current != Component::class.java && current != Any::class.java) {
                            for (rule in current.getDeclaredAnnotationsByType(RequiresComponent::class.java)) {
                                add(ComponentCondition(rule.components.toList(), rule.search, rule.match, excluded = false))
                            }
                            for (rule in current.getDeclaredAnnotationsByType(ExcludesComponent::class.java)) {
                                add(ComponentCondition(rule.components.toList(), rule.search, rule.match, excluded = true))
                            }
                            current = current.superclass
                        }
                    },
                )
            }
        }

        fun of(type: Class<*>): ComponentRules = cache.get(type)
    }
}
