package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import ru.hollowhorizon.hollowengine.client.editor.GizmoEditMode
import ru.hollowhorizon.hollowengine.client.editor.GizmoTarget
import ru.hollowhorizon.hollowengine.client.editor.GizmoTransformValues
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.client.utils.math.conjugate
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.authoredLocalTransform
import ru.hollowhorizon.hollowengine.common.utils.math.*

/**
 * World-space gizmo target for any non-root [SceneObject] (authored node or imported bone) inside a
 * [HollowIdePrefabDocument], writing local transforms back via [SceneEdit.Pose].
 */
internal class SceneObjectGizmoTarget(
    private val document: HollowIdePrefabDocument,
    private val node: SceneObject,
) : GizmoTarget {
    private val startLocal = TrsTransformF().set(node.authoredLocalTransform)
    private val parentWorldRotation = node.parent?.let(::worldRotationOf) ?: QuatF.IDENTITY
    private val worldToParent = node.parent?.worldTransform?.let { parentMatrix ->
        MutableMat4f().takeIf(parentMatrix::invert)
    }

    val isConstrained: Boolean get() = SceneConstraintSolver.hasEffectiveConstraint(node)

    override val values = GizmoTransformValues(
        Vec3f(node.worldTransform.getTranslation()),
        worldRotationOf(node),
        Vec3f(startLocal.scale),
    )

    override fun place(values: GizmoTransformValues, mode: GizmoEditMode) {
        if (isConstrained) return
        val next = TrsTransformF().set(startLocal)
        when (mode) {
            GizmoEditMode.TRANSLATE -> {
                val localPos =
                    worldToParent?.transform(values.translation, 1f, MutableVec3f()) ?: Vec3f(values.translation)
                next.setCompositionOf(localPos, startLocal.rotation, startLocal.scale)
            }

            GizmoEditMode.ROTATE -> next.setCompositionOf(
                startLocal.translation,
                parentWorldRotation.conjugate() * values.rotation,
                startLocal.scale,
            )

            GizmoEditMode.SCALE -> next.setCompositionOf(
                startLocal.translation,
                startLocal.rotation,
                Vec3f(values.scale),
            )
        }
        writePose(next)
    }

    override fun restore() {
        if (isConstrained) return
        writePose(startLocal)
    }

    override val canReset: Boolean get() = !isConstrained

    override fun reset(mode: GizmoEditMode): Boolean {
        if (isConstrained) return false
        val rest = node.modelSource?.restTransform
        val next = TrsTransformF().set(startLocal)
        when (mode) {
            GizmoEditMode.TRANSLATE -> next.setCompositionOf(
                rest?.translation ?: Vec3f.ZERO,
                startLocal.rotation,
                startLocal.scale,
            )

            GizmoEditMode.ROTATE -> next.setCompositionOf(
                startLocal.translation,
                rest?.rotation ?: QuatF.IDENTITY,
                startLocal.scale,
            )

            GizmoEditMode.SCALE -> next.setCompositionOf(
                startLocal.translation,
                startLocal.rotation,
                rest?.scale ?: Vec3f.ONES,
            )
        }
        writePose(next)
        return true
    }

    override fun beginEdit() = document.history.begin()

    override fun endEdit() = document.history.commit()

    private fun writePose(pose: TrsTransformF) {
        if (node.isRemoved || isConstrained) return
        val normalized = pose.copyValidatedPoseTo(TrsTransformF()) ?: return
        document.edit(
            SceneEdit.Pose(node.address, node.editPoseData(), SceneTreeData.writePose(normalized)),
            mergeKey = "pose:${node.address}",
        )
    }

    private fun worldRotationOf(target: SceneObject): QuatF {
        var combined = QuatF.IDENTITY
        val chain = generateSequence(target) { it.parent }.toList().asReversed()
        for (item in chain) {
            combined *= item.localTransform.rotation
        }
        return combined
    }
}
