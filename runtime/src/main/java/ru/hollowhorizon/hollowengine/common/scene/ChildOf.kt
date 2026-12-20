package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorDescription
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorRange
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.eulerRotationXyz

private const val LANG = "hollowengine.component.hollowengine.constraint.child_of"

/**
 * Constrains a [SceneObject] to follow [target]'s world transform with a local offset, without reparenting the scene
 * hierarchy.
 *
 * Evaluated as a [ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseContributor] at
 * `PosePriorities.CONSTRAINT`: `animator -> .anim/overrides -> Child Of -> authored constraints -> IK`.
 */
@Registerable
@RequiresExtension(ComponentOwner::class)
@AllowMultiple
@Syncable
@SerialName(ChildOf.TYPE_ID)
@EditorName(LANG)
@EditorDescription("$LANG.hint")
@EditorCategory("hollowengine.gui.component_categories.animation")
@EditorIcon("hollowengine:textures/gui/icons/link.svg")
class ChildOf(
    target: SceneAddress? = null,
    @EditorName("$LANG.positionOffset")
    @EditorDescription("$LANG.positionOffset.hint")
    var positionOffset: Vec3f = Vec3f.ZERO,
    @EditorName("$LANG.rotationOffset")
    @EditorDescription("$LANG.rotationOffset.hint")
    var rotationOffset: Vec3f = Vec3f.ZERO,
    @EditorName("$LANG.scaleOffset")
    @EditorDescription("$LANG.scaleOffset.hint")
    var scaleOffset: Vec3f = Vec3f.ONES,
    @EditorName("$LANG.weight")
    @EditorRange(0.0, 1.0, slider = true)
    var weight: Float = 1f,
) : Component(), ComponentValidation {
    override fun configurationProblem(scene: Scene): String? {
        val address = targetAddress ?: return null
        if (address.isScene) return "Child Of requires a node target"
        if (!address.isExternal && address.relative) return "A scene constraint requires an explicit node path"
        val target = scene.resolveTarget(address) as? SceneObject
        return if (target?.spatialScope == null) null else "Child Of requires a target in the same coordinate space"
    }

    override fun configurationProblem(node: SceneObject): String? {
        val address = targetAddress ?: return null
        if (address.isScene) return "Child Of requires a node target"
        val target = node.resolveAddress(address) ?: return null
        return if (node.sharesSpaceWith(target)) null else "Child Of requires a target in the same coordinate space"
    }

    @EditorName("$LANG.target")
    @EditorDescription("$LANG.target.hint")
    var target: SceneObject? by nodeRef(target)

    val targetAddress: SceneAddress? get() = refAddress("target")

    /** Local offset rotation as a normalized quaternion (Euler X -> Y -> Z). */
    fun offsetOrientation(): QuatF = eulerRotationXyz(sanitizeVector(rotationOffset, Vec3f.ZERO)).normed()

    /** Local offset transform matrix `T(positionOffset) * R(rotationOffset) * S(scaleOffset)`. */
    fun localOffsetMatrix(result: MutableMat4f = MutableMat4f()): Mat4f = result
        .setIdentity()
        .translate(sanitizeVector(positionOffset, Vec3f.ZERO))
        .rotate(offsetOrientation())
        .scale(sanitizeVector(scaleOffset, Vec3f.ONES))

    companion object {
        const val TYPE_ID = "hollowengine:constraint/child_of"

        private fun sanitizeVector(value: Vec3f, fallback: Vec3f): Vec3f =
            if (value.x.isFinite() && value.y.isFinite() && value.z.isFinite()) value else fallback
    }
}
