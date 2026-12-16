package ru.hollowhorizon.hollowengine.common.ui.scene

import ru.hollowhorizon.hollowengine.common.scene.*

/** A standalone widget prefab gets an implicit surface while it is being edited. */
interface UiContentHost

object UiHierarchy {
    internal fun previewParent(owner: ComponentOwner, members: List<ComponentPath.Member>): Class<*>? =
        if (owner is SceneObject && owner.scene.context is UiContentHost &&
            members.any { UiWidget::class.java.isAssignableFrom(it.type) }
        ) UiSurface::class.java else null

    internal fun referenceProblem(node: SceneObject, parent: SceneObject): String? =
        anchorMoveProblem(node, parent) ?: SurfaceImages.placementProblem(node, parent)

    internal fun surfaceOf(node: SceneObject?): SceneObject? =
        if (node?.childScope is UiSurface) node else (node?.scope as? UiSurface)?.sceneObject

    private fun anchorMoveProblem(branch: SceneObject, parent: SceneObject): String? {
        if (branch.parent?.childScope is LocalSceneScope) return null
        val source = surfaceOf(branch.parent) ?: return null
        if (source === surfaceOf(parent)) return null
        fun check(node: SceneObject): String? {
            val target = node.componentOfType<UiAnchor>(true)?.target
            if (target != null && node.isInBranch(branch) != target.isInBranch(branch))
                return "Moving this branch would split an anchor across UI surfaces"
            return if (node.childScope is LocalSceneScope) null else node.children.firstNotNullOfOrNull(::check)
        }
        return check(source)
    }
}
