package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import ru.hollowhorizon.hollowengine.client.editor.GizmoEditMode
import ru.hollowhorizon.hollowengine.client.editor.GizmoTarget
import ru.hollowhorizon.hollowengine.client.editor.GizmoTransformValues
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeVfxDocument
import ru.hollowhorizon.hollowengine.client.utils.math.conjugate
import ru.hollowhorizon.hollowengine.client.vfx.VfxSpace
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.*
import ru.hollowhorizon.hollowengine.common.vfx.VfxProperty
import ru.hollowhorizon.hollowengine.common.vfx.VfxTransform

/**
 * World-space gizmo target for any non-root [SceneObject] (authored node or imported bone) inside a
 * [HollowIdePrefabDocument], writing local transforms back via [SceneEdit.Pose].
 */
internal class SceneObjectGizmoTarget(
    private val document: HollowIdePrefabDocument,
    private val node: SceneObject,
) : GizmoTarget {
    private val startLocal = TrsTransformF().set(
        if (node.modelSource == null) node.persistedPose else node.restTransform,
    )
    private val parentWorldRotation = node.parent?.let(::worldRotationOf) ?: QuatF.IDENTITY
    private val worldToParent = node.parent?.worldTransform?.let { parentMatrix ->
        MutableMat4f().takeIf(parentMatrix::invert)
    }

    override val values = GizmoTransformValues(
        Vec3f(node.worldTransform.getTranslation()),
        worldRotationOf(node),
        Vec3f(startLocal.scale),
    )

    override fun place(values: GizmoTransformValues, mode: GizmoEditMode) {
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
        writePose(startLocal)
    }

    override val canReset: Boolean get() = true

    override fun reset(mode: GizmoEditMode): Boolean {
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
        if (node.isRemoved) return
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

/**
 * Gizmo target for a timeline-capable VFX node inside [branchRoot]. Writes only the manipulated
 * transform channel back via [HollowIdeVfxDocument.editNodePose] so timeline recording and held
 * overrides behave transparently.
 */
internal class VfxNodeTarget(
    private val document: HollowIdeVfxDocument,
    private val state: SceneEditorState,
    private val address: SceneAddress,
    private val branchRoot: SceneObject,
    node: SceneObject,
    private val start: VfxTransform,
) : GizmoTarget {
    private val parentNode = node.parent?.takeIf { it !== branchRoot }
    private val parentRotation = MutableQuatF()
    private val worldToParent: MutableMat4f?
    override val values: GizmoTransformValues

    init {
        val nodeMatrix = MutableMat4f()
        val nodePos = MutableVec3f()
        val nodeRot = MutableQuatF()
        val nodeScale = MutableVec3f(Vec3f.ONES)
        VfxSpace.computePose(branchRoot, node, nodeMatrix, nodePos, nodeRot, nodeScale)
        values = GizmoTransformValues(Vec3f(nodePos.x, nodePos.y, nodePos.z), nodeRot.copy(), start.scale)

        val parentMatrix = MutableMat4f()
        val parentPos = MutableVec3f()
        val parentScale = MutableVec3f(Vec3f.ONES)
        if (parentNode != null) {
            VfxSpace.computePose(branchRoot, parentNode, parentMatrix, parentPos, parentRotation, parentScale)
            worldToParent = MutableMat4f().takeIf(parentMatrix::invert)
        } else {
            worldToParent = null
        }
    }

    override fun place(values: GizmoTransformValues, mode: GizmoEditMode) = write(
        when (mode) {
            GizmoEditMode.TRANSLATE -> start.copy(
                position = worldToParent?.transform(values.translation, 1f, MutableVec3f())
                    ?: VfxSpace.toLocalPoint(branchRoot, parentNode, values.translation),
            )

            GizmoEditMode.ROTATE -> start.copy(rotation = (parentRotation.conjugate() * values.rotation).eulerDegreesXyz())
            GizmoEditMode.SCALE -> start.copy(scale = values.scale)
        },
    )

    override fun restore() {
        write(start)
        state.session.release(address, Placement)
    }

    override val canReset: Boolean get() = true

    override fun reset(mode: GizmoEditMode): Boolean {
        write(
            when (mode) {
                GizmoEditMode.TRANSLATE -> start.copy(position = Vec3f.ZERO)
                GizmoEditMode.ROTATE -> start.copy(rotation = Vec3f.ZERO)
                GizmoEditMode.SCALE -> start.copy(scale = Vec3f.ONES)
            },
        )
        return true
    }

    override fun beginEdit() = state.beginGesture()

    override fun endEdit() = state.endGesture()

    private fun write(placed: VfxTransform) = document.editNodePose(address, placed)

    private fun QuatF.copy(): QuatF = QuatF(x, y, z, w)
}

private val Placement = listOf(VfxProperty.POSITION, VfxProperty.ROTATION, VfxProperty.SCALE)

internal val GizmoEditMode.property: VfxProperty
    get() = when (this) {
        GizmoEditMode.TRANSLATE -> VfxProperty.POSITION
        GizmoEditMode.ROTATE -> VfxProperty.ROTATION
        GizmoEditMode.SCALE -> VfxProperty.SCALE
    }
