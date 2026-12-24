package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorDefault
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorDescription
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorRange
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.eulerRotationXyz

private const val ZERO_OFFSET = "[0,0,0]"
private const val UNIT_SCALE = "[1,1,1]"
private const val LANG = "hollowengine.component.hollowengine.constraint.child_of"

/** A node follows visually. A scene moves its owner once after the target has finished posing. */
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
    @EditorDefault(ZERO_OFFSET)
    var positionOffset: Vec3f = Vec3f.ZERO,
    @EditorName("$LANG.rotationOffset")
    @EditorDescription("$LANG.rotationOffset.hint")
    @EditorDefault(ZERO_OFFSET)
    var rotationOffset: Vec3f = Vec3f.ZERO,
    @EditorName("$LANG.scaleOffset")
    @EditorDescription("$LANG.scaleOffset.hint")
    @EditorDefault(UNIT_SCALE)
    var scaleOffset: Vec3f = Vec3f.ONES,
    @EditorName("$LANG.weight")
    @EditorRange(0.0, 1.0, slider = true)
    @EditorDefault("1.0")
    var weight: Float = 1f,
    @EditorName("$LANG.collision")
    @EditorDescription("$LANG.collision.hint")
    var collision: SceneCollision = SceneCollision.RESPECT,
) : Component(), ComponentValidation {
    override fun configurationProblem(owner: ComponentOwner) = targetProblem(owner, targetAddress)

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

        internal fun targetProblem(owner: ComponentOwner, address: SceneAddress?): String? {
            if (address == null) return null
            if (address.isScene) return "Child Of requires a node target"
            if (owner is Scene && !address.isExternal && address.relative)
                return "A scene constraint requires an explicit node path"
            val target = owner.resolveTarget(address) as? SceneObject ?: return null
            return if ((owner as? SceneObject)?.spatialBoundary === target.spatialBoundary) null
            else "Child Of requires a target in the same coordinate space"
        }

        private fun sanitizeVector(value: Vec3f, fallback: Vec3f): Vec3f =
            if (value.x.isFinite() && value.y.isFinite() && value.z.isFinite()) value else fallback
    }
}
