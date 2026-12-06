package ru.hollowhorizon.hollowengine.client.ui.ide.files.montage

import ru.hollowhorizon.hollowengine.client.editor.GizmoEditMode
import ru.hollowhorizon.hollowengine.client.editor.GizmoTarget
import ru.hollowhorizon.hollowengine.client.editor.GizmoTransformValues
import ru.hollowhorizon.hollowengine.client.editor.SceneGizmoHost
import ru.hollowhorizon.hollowengine.client.ui.ide.files.PrefabOpEditor
import ru.hollowhorizon.hollowengine.client.utils.math.conjugate
import ru.hollowhorizon.hollowengine.common.animation.NodeTrackProperty
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.models.poseName
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.*
import java.util.UUID

/**
 * World-space transform gizmo target for an articulated bone inside the montage preview model.
 * Converts world-space drag/keyboard edits back into the bone's additive [BonePoseOffset]
 * over rest and underlying clip poses, respecting timeline auto-key vs. playhead hold.
 */
internal class MontageBoneGizmoTarget(
    private val session: MontageTimelineSession,
    private val boneNode: SceneObject,
    private val boneName: String = if (boneNode.modelSource != null) boneNode.poseName else boneNode.name,
) : GizmoTarget {
    private val startPose = session.bonePose(boneName)
    private val startLocal = TrsTransformF().set(boneNode.localTransform)
    private val parentWorldRotation = boneNode.parent?.let(::worldRotationOf) ?: QuatF.IDENTITY
    private val worldToParent = boneNode.parent?.worldTransform?.let { parentMatrix ->
        MutableMat4f().takeIf(parentMatrix::invert)
    }

    override val values = GizmoTransformValues(
        Vec3f(boneNode.worldTransform.getTranslation()),
        worldRotationOf(boneNode),
        Vec3f(startPose.scale),
    )

    override fun place(values: GizmoTransformValues, mode: GizmoEditMode) {
        if (SceneConstraintSolver.hasEffectiveConstraint(boneNode)) return
        when (mode) {
            GizmoEditMode.TRANSLATE -> {
                val localPos =
                    worldToParent?.transform(values.translation, 1f, MutableVec3f()) ?: Vec3f(values.translation)
                val nextOffset = startPose.position + (localPos - Vec3f(startLocal.translation))
                session.editBone(boneName, NodeTrackProperty.POSITION, nextOffset)
            }

            GizmoEditMode.ROTATE -> {
                val localRot = parentWorldRotation.conjugate() * values.rotation
                val deltaRot = startLocal.rotation.conjugate() * localRot
                val nextRot = MutableQuatF(startPose.rotation).mul(deltaRot).norm().eulerDegreesXyz()
                session.editBone(boneName, NodeTrackProperty.ROTATION, nextRot)
            }

            GizmoEditMode.SCALE -> {
                session.editBone(boneName, NodeTrackProperty.SCALE, Vec3f(values.scale))
            }
        }
    }

    override fun restore() {
        if (SceneConstraintSolver.hasEffectiveConstraint(boneNode)) return
        session.editBone(boneName, NodeTrackProperty.POSITION, startPose.position)
        session.editBone(boneName, NodeTrackProperty.ROTATION, startPose.rotation.eulerDegreesXyz())
        session.editBone(boneName, NodeTrackProperty.SCALE, startPose.scale)
    }

    override val canReset: Boolean get() = !SceneConstraintSolver.hasEffectiveConstraint(boneNode)

    override fun reset(mode: GizmoEditMode): Boolean {
        if (SceneConstraintSolver.hasEffectiveConstraint(boneNode)) return false
        when (mode) {
            GizmoEditMode.TRANSLATE -> session.editBone(boneName, NodeTrackProperty.POSITION, Vec3f.ZERO)
            GizmoEditMode.ROTATE -> session.editBone(boneName, NodeTrackProperty.ROTATION, Vec3f.ZERO)
            GizmoEditMode.SCALE -> session.editBone(boneName, NodeTrackProperty.SCALE, Vec3f.ONES)
        }
        return true
    }

    override fun beginEdit() = session.beginEditGesture()

    override fun endEdit() = session.endEditGesture()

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
 * Exposes component-specific 3D handles (colliders, decals, VFX shapes) on the montage's preview
 * model scene tree and routes handle edits back through [MontageTimelineSession.editComponentSpec].
 */
internal class MontageSceneGizmoHost(
    private val state: MontageEditorState,
) : SceneGizmoHost {
    override val root: SceneObject get() = state.viewer.mount.sceneRoot
    override val selectedNode: SceneObject? get() = state.nodeAt(state.selectedPath)
    override val selectedComponentId: UUID? get() = state.selectedComponent?.id
    override val showComponentHandles: Boolean
        get() = state.showColliders || state.selectedComponent != null

    override fun beginEdit() = state.session.beginEditGesture()

    override fun endEdit() = state.session.endEditGesture()

    override fun <T : Any> editComponent(node: SceneObject, componentId: UUID, next: T, mergeKey: String?) {
        if (node.isRemoved) return
        val path = PrefabOpEditor.relativePath(root, node)
        val key = MontageComponentKey(path, componentId)
        val entry = state.session.componentEntry(key) ?: return
        state.session.editComponentSpec(key, entry, next, mergeKey = mergeKey)
    }
}
