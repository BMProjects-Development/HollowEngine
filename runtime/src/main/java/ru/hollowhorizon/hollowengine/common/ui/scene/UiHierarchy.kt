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

    internal fun surfaceOf(node: SceneObject?): SceneObject? {
        if (node?.scene?.context is ComponentDocument) {
            if (node.hasType<UiSurface>(true)) return node
            return node.enclosingBoundary()?.takeIf { it.hasType<UiSurface>(true) }
        }
        return if (node?.childScope is UiSurface) node else (node?.scope as? UiSurface)?.sceneObject
    }

    internal fun anchorProblem(node: SceneObject, address: SceneAddress?): String? {
        if (address == null) return null
        if (address.owner != null) return "An anchor must target the same UI surface"
        val target = node.resolveAddress(address) ?: return null
        return if (surfaceOf(node) !== surfaceOf(target)) "An anchor must target the same UI surface" else null
    }

    internal fun configurationProblem(node: SceneObject, config: ComponentConfig): String? = when {
        config.isType<UiAnchor>() -> anchorProblem(node, config.refAddress("target"))
        config.isType<UiImage>() || config.isType<UiFilter>() || config.isType<UiBackground>() ->
            SurfaceImages.problem(node, config)
        else -> null
    }

    private fun anchorMoveProblem(branch: SceneObject, parent: SceneObject): String? {
        if (branch.parent?.hasType<UiSceneView>(true) == true) return null
        val source = surfaceOf(branch.parent) ?: return null
        if (source === surfaceOf(parent)) return null
        fun check(node: SceneObject): String? {
            val target = node.componentOfType<UiAnchor>(true)?.target
                ?: node.config<UiAnchor>(true)?.refAddress("target")?.let(node::resolveAddress)
            if (target != null && node.isInBranch(branch) != target.isInBranch(branch))
                return "Moving this branch would split an anchor across UI surfaces"
            return if (node.hasType<UiSceneView>(true)) null else node.children.firstNotNullOfOrNull(::check)
        }
        return check(source)
    }
}
