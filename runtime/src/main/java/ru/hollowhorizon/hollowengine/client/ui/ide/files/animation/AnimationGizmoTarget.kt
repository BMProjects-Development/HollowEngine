package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import ru.hollowhorizon.hollowengine.client.editor.GizmoEditMode
import ru.hollowhorizon.hollowengine.client.editor.GizmoTarget
import ru.hollowhorizon.hollowengine.client.editor.GizmoTransformValues
import ru.hollowhorizon.hollowengine.client.editor.SceneGizmoHost
import ru.hollowhorizon.hollowengine.client.utils.math.conjugate
import ru.hollowhorizon.hollowengine.common.animation.NodeTrackProperty
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.*
import java.util.UUID

/**
 * World-space transform gizmo target for an articulated bone or node inside an animation preview scene.
 * Converts world-space drag/keyboard edits back into the node's additive [BonePoseOffset]
 * over rest and underlying clip poses, respecting timeline auto-key vs. playhead hold.
 */
internal class AnimationBoneGizmoTarget(
    private val session: AnimationTimelineSession,
    private val boneNode: SceneObject,
    private val nodeAddress: SceneAddress = session.addressFor(boneNode),
) : GizmoTarget {
    private val startPose = session.bonePose(nodeAddress)
    private val startLocal = TrsTransformF().set(boneNode.localTransform)
    private val parentWorldRotation = boneNode.parentRotation
    private val worldToParent = boneNode.parentTransform?.let { parentMatrix ->
        MutableMat4f().takeIf(parentMatrix::invert)
    }

    override val values = GizmoTransformValues(
        Vec3f(boneNode.worldTransform.getTranslation()),
        parentWorldRotation * startLocal.rotation,
        Vec3f(startPose.scale),
    )

    override fun place(values: GizmoTransformValues, mode: GizmoEditMode) {
        if (SceneConstraintSolver.hasEffectiveConstraint(boneNode)) return
        when (mode) {
            GizmoEditMode.TRANSLATE -> {
                val localPos =
                    worldToParent?.transform(values.translation, 1f, MutableVec3f()) ?: Vec3f(values.translation)
                val nextOffset = startPose.position + (localPos - Vec3f(startLocal.translation))
                session.editBone(nodeAddress, NodeTrackProperty.POSITION, nextOffset)
            }

            GizmoEditMode.ROTATE -> {
                val localRot = parentWorldRotation.conjugate() * values.rotation
                val deltaRot = startLocal.rotation.conjugate() * localRot
                val current = session.boneValue(nodeAddress, NodeTrackProperty.ROTATION)
                val nextRot = MutableQuatF(startPose.rotation).mul(deltaRot).norm().eulerDegreesXyz(current)
                session.editBone(nodeAddress, NodeTrackProperty.ROTATION, nextRot)
            }

            GizmoEditMode.SCALE -> {
                session.editBone(nodeAddress, NodeTrackProperty.SCALE, Vec3f(values.scale))
            }
        }
    }

    override fun restore() = session.restartEditGesture()

    override val canReset: Boolean get() = !SceneConstraintSolver.hasEffectiveConstraint(boneNode)

    override fun reset(mode: GizmoEditMode): Boolean {
        if (SceneConstraintSolver.hasEffectiveConstraint(boneNode)) return false
        when (mode) {
            GizmoEditMode.TRANSLATE -> session.editBone(nodeAddress, NodeTrackProperty.POSITION, Vec3f.ZERO)
            GizmoEditMode.ROTATE -> session.editBone(nodeAddress, NodeTrackProperty.ROTATION, Vec3f.ZERO)
            GizmoEditMode.SCALE -> session.editBone(nodeAddress, NodeTrackProperty.SCALE, Vec3f.ONES)
        }
        return true
    }

    override fun beginEdit() = session.beginEditGesture()

    override fun endEdit() = session.endEditGesture()

}

/**
 * Exposes component-specific 3D handles (colliders, decals, VFX shapes) on the animation's preview
 * model scene tree and routes handle edits back through [AnimationTimelineSession.editComponentSpec].
 */
internal class AnimationSceneGizmoHost(
    private val state: AnimationEditorState,
) : SceneGizmoHost {
    override val root: SceneObject get() = state.viewer.mount.sceneRoot
    override val selectedNode: SceneObject? get() = state.nodeAt(state.selectedPath)
    override val selectedComponentId: UUID? get() = state.selectedComponent?.id
    override val showComponentHandles: Boolean
        get() = state.showColliders || state.selectedComponent != null

    override fun beginEdit() = state.session.beginEditGesture()

    override fun endEdit() = state.session.endEditGesture()

    override fun restoreEdit(restore: () -> Unit) = state.session.restartEditGesture()

    override fun <T : Any> editComponent(node: SceneObject, componentId: UUID, next: T, mergeKey: String?) {
        if (node.isRemoved) return
        val path = PrefabOpEditor.relativePath(root, node)
        val key = AnimationComponentKey(path, componentId)
        val entry = state.session.componentEntry(key) ?: return
        state.session.editComponentSpec(key, entry, next, mergeKey = mergeKey)
    }
}

internal class SceneMotionGizmoTarget(
    private val session: AnimationTimelineSession, private val address: SceneAddress = SceneAddress.scene(),
) : GizmoTarget {
    override val values = session.bonePose(address).let { GizmoTransformValues(it.position, it.rotation, Vec3f.ONES) }
    override val canReset get() = true
    override fun canEdit(mode: GizmoEditMode) = mode != GizmoEditMode.SCALE
    override fun beginEdit() = session.beginEditGesture()
    override fun endEdit() = session.endEditGesture()
    override fun restore() = session.restartEditGesture()

    override fun place(values: GizmoTransformValues, mode: GizmoEditMode) {
        when (mode) {
            GizmoEditMode.TRANSLATE -> session.editBone(address, NodeTrackProperty.POSITION, values.translation)
            GizmoEditMode.ROTATE -> session.editBone(address, NodeTrackProperty.ROTATION,
                values.rotation.eulerDegreesXyz(session.boneValue(address, NodeTrackProperty.ROTATION)))
            GizmoEditMode.SCALE -> Unit
        }
    }

    override fun reset(mode: GizmoEditMode): Boolean {
        if (!canEdit(mode)) return false
        place(GizmoTransformValues(session.rest(address, NodeTrackProperty.POSITION),
            eulerRotationXyz(session.rest(address, NodeTrackProperty.ROTATION)), Vec3f.ONES), mode)
        return true
    }
}
