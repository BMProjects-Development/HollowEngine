package ru.hollowhorizon.hollowengine.common.ui.scene

import ru.hollowhorizon.hollowengine.common.scene.*
import java.util.UUID

/** An editor can present a detached widget prefab in a virtual surface. */
interface UiContentHost

/** Structural checks use declared components, including disabled ones. */
object UiHierarchy {
    private enum class Scope { WORLD, UI, LEAF, INCOMPLETE }

    private fun childScope(scope: Scope, types: List<Class<*>>): Scope = when {
        UiSurface::class.java in types && scope == Scope.WORLD -> Scope.UI
        scope != Scope.UI -> scope
        types.count(::isWidget) > 1 -> Scope.INCOMPLETE
        types.any { UiContainer::class.java.isAssignableFrom(it) } -> Scope.UI
        types.any { UiWidget::class.java.isAssignableFrom(it) } -> Scope.LEAF
        else -> Scope.INCOMPLETE
    }

    private fun rootScope(root: SceneObject, types: List<Class<*>>? = null): Scope =
        if (root.scene.context is UiContentHost && (types ?: root.types()).any(::isWidget))
            Scope.UI else Scope.WORLD

    private fun scopeBelow(node: SceneObject, activeOnly: Boolean = false): Scope {
        val scope = node.parent?.let { scopeBelow(it, activeOnly) } ?: rootScope(node)
        if (scope == Scope.WORLD && node.componentOfType<UiSurface>(includeDisabled = true) == null)
            return Scope.WORLD
        val child = childScope(scope, node.types())
        if (!activeOnly || child != Scope.UI) return child
        val enabled = if (scope == Scope.WORLD) node.hasEnabledComponent<UiSurface>()
        else node.hasEnabledComponent<UiContainer>()
        return if (enabled) Scope.UI else Scope.INCOMPLETE
    }

    private fun SceneObject.types(except: UUID? = null): List<Class<*>> =
        components.mapNotNull { (id, value) -> if (id == except) null else value.javaClass }

    private fun isWidget(type: Class<*>) = UiWidget::class.java.isAssignableFrom(type)
    private fun isModifier(type: Class<*>) = UiWidgetModifier::class.java.isAssignableFrom(type)
    private fun isSpatial(type: Class<*>) = ComponentRules.of(type).worldSpace

    /** Invalid resource data stays attached for repair, but cannot activate in the wrong space. */
    internal fun permitsActivation(node: SceneObject, value: Any): Boolean {
        if (value !is UiWidget && value !is UiWidgetModifier && !isSpatial(value.javaClass)) return true
        val scope = node.parent?.let { scopeBelow(it, activeOnly = true) } ?: rootScope(node)
        if (isSpatial(value.javaClass)) return scope == Scope.WORLD &&
            (value !is UiMarker || node.hasEnabledComponent<ScreenProjection>())
        if (scope != Scope.UI || !node.hasEnabledComponent<UiWidget>()) return false
        return checkNode(scope, node.types(), node.children.isNotEmpty()) == null
    }

    internal fun affectsScope(value: Any) = value is UiSurface || value is UiWidget ||
        value is UiWidgetModifier || value is ScreenProjection

    private fun controlsChildren(type: Class<*>) = isWidget(type) || type == UiSurface::class.java

    private fun checkNode(scope: Scope, types: List<Class<*>>, hasChildren: Boolean): String? {
        if (scope == Scope.LEAF) return "A leaf widget cannot contain children"
        val widget = types.firstOrNull(::isWidget)
        if (widget != null && scope != Scope.UI) return "A widget requires a surface or container parent"
        if (types.count(::isWidget) > 1) return "Only one widget is allowed per node"
        if (widget == null && types.any(::isModifier)) return "A UI modifier requires a widget on the same node"
        if (widget != null && hasChildren && !UiContainer::class.java.isAssignableFrom(widget))
            return "A leaf widget cannot contain children"
        if (scope != Scope.WORLD && types.any(::isSpatial))
            return "A world component cannot use a widget's pixel transform"
        if (widget != null) for (type in types) {
            val restriction = type.getAnnotation(RequiresWidget::class.java) ?: continue
            if (restriction.types.none { it.java.isAssignableFrom(widget) })
                return "${type.simpleName} requires ${restriction.types.joinToString(" or ") { it.java.simpleName }}"
        }
        if (UiMarker::class.java in types && ScreenProjection::class.java !in types)
            return "A marker requires a screen projection"
        return null
    }

    private fun problem(node: SceneObject, scope: Scope, types: List<Class<*>>, recursive: Boolean): String? {
        checkNode(scope, types, node.children.isNotEmpty())?.let { return "${node.address.path.joinToString("/")}: $it" }
        if (recursive && node.children.isNotEmpty()) {
            val children = childScope(scope, types)
            for (child in node.children) problem(child, children, child.types(), true)?.let { return it }
        }
        return null
    }

    fun attachmentProblem(node: SceneObject, type: Class<*>, replacing: UUID? = null): String? {
        if (!isWidget(type) && !isModifier(type) && !isSpatial(type)) return null
        val types = node.types(replacing) + type
        val scope = node.parent?.let(::scopeBelow) ?: rootScope(node, types)
        return problem(node, scope, types, controlsChildren(type))
    }

    fun removalProblem(node: SceneObject, id: UUID): String? {
        val type = node.component(id)?.javaClass ?: return null
        if (!controlsChildren(type) && type != ScreenProjection::class.java) return null
        val types = node.types(id)
        val scope = node.parent?.let(::scopeBelow) ?: rootScope(node, types)
        return problem(node, scope, types, controlsChildren(type))
    }

    fun placementProblem(node: SceneObject, parent: SceneObject): String? =
        problem(node, scopeBelow(parent), node.types(), true) ?: anchorMoveProblem(node, parent)
            ?: SurfaceImages.placementProblem(node, parent)

    internal fun surfaceOf(node: SceneObject?): SceneObject? =
        generateSequence(node) { it.parent }.firstOrNull { it.componentOfType<UiSurface>(true) != null }

    private fun anchorMoveProblem(branch: SceneObject, parent: SceneObject): String? {
        val source = surfaceOf(branch.parent) ?: return null
        if (source === surfaceOf(parent)) return null
        fun check(node: SceneObject): String? {
            val target = node.componentOfType<UiAnchor>(true)?.target
            if (target != null && node.isInBranch(branch) != target.isInBranch(branch))
                return "Moving this branch would split an anchor across UI surfaces"
            return node.children.firstNotNullOfOrNull(::check)
        }
        return check(source)
    }

    fun allowsWorldChildren(node: SceneObject): Boolean = scopeBelow(node) == Scope.WORLD

    fun childProblem(parent: SceneObject): String? =
        if (parent.components.values.any { it is UiWidget && it !is UiContainer })
            "A leaf widget cannot contain children" else null

    fun diagnostics(root: SceneObject): List<PrefabDiagnostic> = buildList {
        fun visit(node: SceneObject, scope: Scope) {
            val types = node.types()
            for (value in node.components.values) {
                val issue = if (value is UiAnchor) value.configurationProblem(node) else SurfaceImages.problem(node, value)
                issue?.let {
                    add(PrefabDiagnostic("<editor>", -1, null, PrefabDiagnosticKind.INVALID_DATA, it))
                }
            }
            problem(node, scope, types, false)?.let {
                add(PrefabDiagnostic("<editor>", -1, null, PrefabDiagnosticKind.INVALID_DATA, it))
            }
            val children = childScope(scope, types)
            node.children.forEach { visit(it, children) }
        }
        visit(root, root.parent?.let(::scopeBelow) ?: rootScope(root))
    }
}
