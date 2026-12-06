package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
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
 * Constrains a [SceneObject]'s transient runtime pose to follow [target] with a local transform offset and bounded
 * [influence] (`0..1`), without reparenting the scene hierarchy or baking into authored transforms.
 *
 * Evaluated during the `CONSTRAINT` phase of the pose pipeline:
 * `animator -> montage/overrides -> Child Of constraints -> authored constraints -> IK -> final world matrices`.
 */
@Registerable
@AllowMultiple
@Syncable
@Serializable
@SerialName(ChildOf.TYPE_ID)
@EditorName(LANG)
@EditorDescription("$LANG.hint")
data class ChildOf(
    @EditorName("$LANG.target")
    @EditorDescription("$LANG.target.hint")
    val target: SceneAddress? = null,
    @EditorName("$LANG.influence")
    @EditorDescription("$LANG.influence.hint")
    @EditorRange(min = 0.0, max = 1.0, slider = true)
    val influence: Float = 1f,
    @EditorName("$LANG.positionOffset")
    @EditorDescription("$LANG.positionOffset.hint")
    val positionOffset: Vec3f = Vec3f.ZERO,
    @EditorName("$LANG.rotationOffset")
    @EditorDescription("$LANG.rotationOffset.hint")
    val rotationOffset: Vec3f = Vec3f.ZERO,
    @EditorName("$LANG.scaleOffset")
    @EditorDescription("$LANG.scaleOffset.hint")
    val scaleOffset: Vec3f = Vec3f.ONES,
) {
    /** Clamped finite influence in `[0, 1]`; non-finite values evaluate as `0`. */
    fun effectiveInfluence(): Float = if (influence.isFinite()) influence.coerceIn(0f, 1f) else 0f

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
