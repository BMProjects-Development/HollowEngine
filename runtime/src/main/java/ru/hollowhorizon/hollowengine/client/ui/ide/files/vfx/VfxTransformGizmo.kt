package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.client.editor.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeVfxDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.SceneEditorState
import ru.hollowhorizon.hollowengine.client.utils.math.conjugate
import ru.hollowhorizon.hollowengine.client.vfx.VfxSpace
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.math.*
import ru.hollowhorizon.hollowengine.common.vfx.VfxProperty
import ru.hollowhorizon.hollowengine.common.vfx.VfxTransform

/**
 * The world's gizmo over the effect preview: the same session, projected from the preview camera into the pixels of
 * the panel.
 */
internal class VfxTransformGizmo {
    private val projector = GizmoProjector()
    val session = GizmoSession(projector)

    /** Takes the preview camera; the handles built after this are in panel pixels. */
    fun capture(preview: VfxPreviewState) {
        val width = preview.viewportWidth
        val height = preview.viewportHeight
        val eye = preview.cameraBasis().eye
        projector.capture(
            view = preview.viewMatrix().setTranslation(0f, 0f, 0f),
            projection = preview.perspective(width, height),
            cameraPosition = Vec3(eye.x.toDouble(), eye.y.toDouble(), eye.z.toDouble()),
            fovDegrees = VfxPreviewFieldOfView,
            width = width,
            height = height,
        )
    }
}

/**
 * A node of the effect as the gizmo moves it, placed inside [branchRoot]. Each move writes only the
 * part of the placement it changed, in the parent's space; on a part the timeline drives it becomes a key while the
 * timeline records, and is held until the playhead moves otherwise.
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

    /** Back where it was; what a keyed part held during the transform goes, so the track shows it again. */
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
