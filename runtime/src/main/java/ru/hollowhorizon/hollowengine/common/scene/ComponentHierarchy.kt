package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.common.models.ModelArmature
import ru.hollowhorizon.hollowengine.common.ui.scene.UiHierarchy
import java.util.UUID

/** A proposed branch can be checked before its owner, parent or component list is changed. */
internal class ComponentPath(
    val scene: Scene,
    val parent: ComponentPath?,
    val members: List<Member>,
    private val sceneMembers: List<Member>? = parent?.sceneMembers,
) {
    class Member(val type: Class<*>, val enabled: Boolean, val id: UUID? = null, val scope: SceneScope? = null) {
        val isScope get() = SceneScope::class.java.isAssignableFrom(type)
        var checking = false
        var available = false
    }

    private val boundary = members.firstOrNull { it.isScope }
    private val enclosing: ComponentPath? = parent?.let { if (it.boundary != null) it else it.enclosing }
    fun acceptsExtensions(rules: ComponentRules): Boolean {
        val provider = enclosing?.boundary
        if (provider == null || provider.scope != null) return rules.acceptsExtensions(scene, provider?.scope)
        return rules.extensions.all { it.java.isAssignableFrom(provider.type) }
    }

    fun childProblem(type: Class<*>? = null): String? {
        if (type != null && ComponentRules.of(type).rootOnly) return "${type.simpleName} requires a scene owner"
        var current: ComponentPath? = this
        while (current != null) {
            for (member in current.members) {
                val allowed = ComponentRules.of(member.type).allowedChildren ?: continue
                if (allowed.isEmpty()) return "${member.type.simpleName} cannot contain children"
                if (type != null && allowed.none { it.java.isAssignableFrom(type) })
                    return "${member.type.simpleName} does not allow ${type.simpleName} in its descendants"
            }
            if (current.boundary != null) break
            current = current.parent
        }
        return null
    }

    /** Preview a new child with one initial component, without creating an object or running its lifecycle. */
    fun canCreateChild(type: Class<*>): Boolean {
        val rules = ComponentRules.of(type)
        if (!rules.acceptsType(SceneObject::class) ||
            childProblem(type) != null) return false
        val candidate = Member(type, true)
        val child = ComponentPath(scene, this, listOf(candidate))
        return child.acceptsExtensions(rules) && child.violation(candidate) == null
    }

    /** Evaluate providers from this snapshot, independently of callback and load order. */
    fun available(member: Member): Boolean {
        if (member.available) return true
        if (!member.enabled || member.checking || parent?.childProblem(member.type) != null) return false
        if (!acceptsExtensions(ComponentRules.of(member.type))) return false
        var host = enclosing
        while (host?.boundary?.type?.let { TemplateChildrenOwner::class.java.isAssignableFrom(it) } == true) host = host.enclosing
        if (host != null && !host.available(checkNotNull(host.boundary))) return false
        member.checking = true
        member.available = violation(member, active = true) == null
        member.checking = false
        return member.available
    }

    fun matches(rule: ComponentCondition, subject: Member? = null, active: Boolean = false): Boolean {
        val enabledOnly = active && !rule.excluded
        fun found(type: Class<*>): Boolean {
            var current = when (rule.search) {
                ComponentSearch.SCENE -> return sceneMembers?.any { other ->
                    other !== subject && type.isAssignableFrom(other.type) && (!enabledOnly || other.enabled)
                } ?: scene.components.any { (id, value) ->
                    type.isAssignableFrom(value.componentClass) && (!enabledOnly || scene.componentEnabled(id))
                }
                ComponentSearch.SCOPE -> {
                    val host = enclosing ?: return false
                    val provider = host.boundary ?: return false
                    return type.isAssignableFrom(provider.type) && (!enabledOnly || host.available(provider))
                }
                ComponentSearch.SELF, ComponentSearch.SELF_AND_ANCESTORS -> this
                ComponentSearch.PARENT, ComponentSearch.ANCESTORS -> parent
            }
            while (current != null) {
                for (other in current.members) {
                    if (other === subject || !type.isAssignableFrom(other.type)) continue
                    if (!enabledOnly || current.available(other)) return true
                }
                if (rule.search == ComponentSearch.SELF || rule.search == ComponentSearch.PARENT) break
                current = current.parent
            }
            return false
        }
        return when (rule.match) {
            ComponentMatch.ALL -> rule.components.all { found(it.java) }
            ComponentMatch.ANY -> rule.components.any { found(it.java) }
        }
    }

    fun violation(member: Member, active: Boolean = false, editing: ComponentOwner? = null): ComponentCondition? =
        ComponentRules.of(member.type).conditions.firstOrNull { rule ->
            if (matches(rule, member, active) != rule.excluded) return@firstOrNull false
            // A saved component can be missing several prerequisites. Allow repairing one at a time.
            if (editing == null || member.id == null) return@firstOrNull true
            val before = of(editing)
            val previous = before.members.firstOrNull { it.id == member.id } ?: return@firstOrNull true
            before.matches(rule, previous, active = false) != rule.excluded
        }

    companion object {
        fun of(
            owner: ComponentOwner,
            parent: ComponentPath? = (owner as? SceneObject)?.parent?.let { of(it) },
            omit: UUID? = null,
            add: Class<*>? = null,
            scope: SceneScope? = null,
        ): ComponentPath {
            val members = buildList {
                for ((id, value) in owner.components) {
                    if ((value is Component || value is ComponentConfig) && id != omit)
                        add(Member(value.componentClass, owner.componentEnabled(id), id, value as? SceneScope))
                }
                if (add != null) add(Member(add, true, scope = scope))
            }
            val inherited = parent ?: UiHierarchy.previewParent(owner, members)?.let {
                ComponentPath(owner.scene, null, listOf(Member(it, true)))
            }
            return if (owner is Scene) ComponentPath(owner, null, members, members)
            else ComponentPath(inherited?.scene ?: owner.scene, inherited, members)
        }
    }
}

/** Only changes to a type referenced by a rule can invalidate other components. */
internal class ComponentDependencies {
    private val local = mutableSetOf<Class<*>>()
    private val inherited = mutableSetOf<Class<*>>()

    var hasChildRestrictions = false
        private set
    var hasConstraints = false
        private set

    private val providers = mutableMapOf<Class<*>, Set<Class<*>>>()

    fun observe(type: Class<*>) {
        if (type == ChildOf::class.java) hasConstraints = true
        val rules = ComponentRules.of(type)
        val boundary = SceneScope::class.java.isAssignableFrom(type)
        if (type in providers || (rules.conditions.isEmpty() && rules.allowedChildren == null && !boundary)) return
        providers[type] = rules.conditions.filterNot { it.excluded }
            .flatMapTo(mutableSetOf()) { rule -> rule.components.map { it.java } }
        if (rules.allowedChildren != null || boundary) hasChildRestrictions = true
        for (rule in rules.conditions) for (component in rule.components) {
            if (rule.search != ComponentSearch.SELF) inherited.add(component.java)
            if (rule.search == ComponentSearch.SELF || rule.search == ComponentSearch.SELF_AND_ANCESTORS)
                local.add(component.java)
        }
        do {
            val size = inherited.size
            for ((provider, required) in providers) {
                if (inherited.any { it.isAssignableFrom(provider) }) inherited.addAll(required)
            }
        } while (inherited.size != size)
    }

    fun affectsOwner(type: Class<*>) = local.any { it.isAssignableFrom(type) }
    fun affectsChildren(type: Class<*>) = SceneScope::class.java.isAssignableFrom(type) ||
        inherited.any { it.isAssignableFrom(type) } || ComponentRules.of(type).allowedChildren != null
}

internal object ComponentHierarchy {
    fun childProblem(parent: SceneObject): String? =
        if (parent.scene.dependencies.hasChildRestrictions) ComponentPath.of(parent).childProblem() else null

    fun allowsModelSource(node: SceneObject): Boolean =
        ComponentPath.of(node).parent?.childProblem(ModelArmature::class.java) == null

    fun permitsActivation(owner: ComponentOwner, value: Any): Boolean {
        if (value !is Component) return false
        val rules = ComponentRules.of(value.javaClass)
        if (owner is SceneObject && rules.allowedChildren?.isEmpty() == true && owner.children.isNotEmpty()) return false
        if (rules.conditions.isEmpty() && !owner.scene.dependencies.hasChildRestrictions)
            return rules.acceptsExtensions(owner.scene, null)
        val path = ComponentPath.of(owner)
        val member = path.members.firstOrNull { it.id == value.componentId } ?: return false
        return path.available(member)
    }

    private fun problem(
        owner: ComponentOwner, path: ComponentPath, recursive: Boolean, editing: Boolean = false,
    ): String? {
        val node = owner as? SceneObject
        fun issue(message: String) = if (node == null) message else "${node.address.path.joinToString("/")}: $message"
        val source = if (node?.sceneSource?.isModelAsset == true) ModelArmature::class.java else null
        path.parent?.childProblem(source)?.let { return issue(it) }
        for (member in path.members) {
            if (!path.acceptsExtensions(ComponentRules.of(member.type)))
                return issue("${member.type.simpleName} requires an extension missing from the destination scene")
            path.parent?.childProblem(member.type)?.let { return issue(it) }
            val rule = path.violation(member, editing = if (editing) owner else null) ?: continue
            val verb = if (rule.excluded) "excludes" else "requires"
            val join = if (rule.match == ComponentMatch.ALL) " and " else " or "
            val types = rule.components.joinToString(join) { it.java.simpleName }
            return issue("${member.type.simpleName} $verb $types (${rule.search})")
        }
        if (recursive && node != null) {
            for (child in node.children) problem(child, ComponentPath.of(child, path), true, editing)?.let { return it }
        }
        return null
    }

    fun attachmentProblem(owner: ComponentOwner, type: Class<*>, replacing: UUID? = null, scope: SceneScope? = null): String? {
        if (!Component::class.java.isAssignableFrom(type)) return null
        if (SceneScope::class.java.isAssignableFrom(type) &&
            (owner !is SceneObject || owner.components.any { (id, value) -> id != replacing && SceneScope::class.java.isAssignableFrom(value.componentClass) })
        ) return "Only one scope can be attached to a scene object"
        val rules = ComponentRules.of(type)
        if (rules.isUnique) {
            val canonical = ComponentRegistry.canonicalType(type.kotlin)
            for ((id, current) in owner.components) {
                if (id != replacing && ComponentRegistry.canonicalType(current.componentClass.kotlin) == canonical)
                    return "Duplicate unique component ${type.simpleName} on owner"
            }
        }
        if (owner.scene.extensionOrNull<ComponentLoad>() != null) return null
        val dependencies = owner.scene.dependencies
        val recursive = dependencies.affectsChildren(type)
        if (!recursive && rules.conditions.isEmpty() && !dependencies.hasChildRestrictions &&
            !dependencies.affectsOwner(type)
        ) return null
        val path = ComponentPath.of(owner, omit = replacing, add = type, scope = scope)
        problem(owner, path, recursive, editing = true)?.let { return it }
        if (owner is SceneObject && SceneScope::class.java.isAssignableFrom(type) &&
            !TemplateChildrenOwner::class.java.isAssignableFrom(type) && owner.childScope == null)
            return SceneConstraintSolver.splitProblem(owner, descendantsOnly = true)
        return null
    }

    fun removalProblem(owner: ComponentOwner, id: UUID): String? {
        val type = owner.component(id)?.componentClass ?: return null
        val dependencies = owner.scene.dependencies
        val recursive = dependencies.affectsChildren(type)
        if (!recursive && !dependencies.affectsOwner(type)) return null
        return problem(owner, ComponentPath.of(owner, omit = id), recursive, editing = true)
    }

    fun placementProblem(node: SceneObject, parent: SceneObject?): String? {
        val path = ComponentPath.of(node, parent?.let { ComponentPath.of(it) })
        problem(node, path, true)?.let { return it }
        val destination = parent?.takeIf { candidate ->
            candidate.components.values.any { it.hasComponentType<SceneScope>() && !it.hasComponentType<TemplateChildrenOwner>() }
        } ?: parent?.spatialBoundary
        if (node.spatialBoundary !== destination) {
            SceneConstraintSolver.splitProblem(node, descendantsOnly = false)?.let { return it }
        }
        return parent?.let { UiHierarchy.referenceProblem(node, it) }
    }

    fun diagnostics(root: SceneObject): List<PrefabDiagnostic> = buildList {
        fun visit(node: SceneObject, path: ComponentPath) {
            fun report(message: String) {
                add(PrefabDiagnostic("<editor>", -1, null, PrefabDiagnosticKind.INVALID_DATA, message))
            }
            problem(node, path, false)?.let(::report)
            for (value in node.components.values) {
                if (value is ComponentConfig) value.configurationProblem(node)?.let(::report)
                else (value as? ComponentValidation)?.configurationProblem(node)?.let(::report)
            }
            for (child in node.children) visit(child, ComponentPath.of(child, path))
        }
        visit(root, ComponentPath.of(root))
    }
}
