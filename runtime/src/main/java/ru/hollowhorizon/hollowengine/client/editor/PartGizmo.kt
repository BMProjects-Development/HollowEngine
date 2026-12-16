package ru.hollowhorizon.hollowengine.client.editor

import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.common.colliders.resolveNodeWorldTransform
import ru.hollowhorizon.hollowengine.common.scene.SceneConstraintSolver
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.parentTransform
import ru.hollowhorizon.hollowengine.common.utils.math.*

/**
 * A part of an entity's scene under the gizmo.
 */
internal sealed class PartGizmo(
    val entity: Entity,
    val key: String,
) {
    abstract val label: String
    open val canEditTransform: Boolean get() = true

    fun beginGesture() {
        WorldHistory.history.begin()
    }

    fun endGesture() {
        WorldHistory.history.commit()
    }

    /** The part in the world, [partialTick] into the tick. */
    fun worldTransform(partialTick: Float): TrsTransformF = decompose(worldMatrix(partialTick))

    /** The part in the world, [partialTick] into the tick, as a matrix. */
    fun worldMatrix(partialTick: Float): Mat4f = toWorld(partialTick).mul(local(), MutableMat4f())


    /** Moves the part so it ends up where the gizmo puts it. */
    fun apply(values: GizmoTransformValues, partialTick: Float) {
        if (!canEditTransform) return
        val inParent = MutableMat4f()
        toWorld(partialTick).mul(parent(), MutableMat4f()).invert(inParent)
        inParent.mul(TrsTransformF().setCompositionOf(values.translation, values.rotation, values.scale).matrixF)
        place(decompose(inParent))
    }

    /** The part in the outermost model's space. */
    protected abstract fun local(): Mat4f

    /** What the part is placed relative to, in the outermost model's space. */
    protected abstract fun parent(): Mat4f

    /** Writes where the part now is relative to [parent]. */
    protected abstract fun place(relative: TrsTransformF)

    private fun toWorld(partialTick: Float): Mat4f = resolveNodeWorldTransform(entity, partialTick).matrixF

    private fun decompose(matrix: Mat4f): TrsTransformF {
        val translation = MutableVec3f()
        val rotation = MutableQuatF()
        val scale = MutableVec3f()
        matrix.decompose(translation, rotation, scale)
        return TrsTransformF().setCompositionOf(translation, rotation, scale)
    }
}

internal class SceneNodeGizmo(
    entity: Entity,
    private val node: SceneObject,
    private val write: (TrsTransformF) -> Unit,
    key: String,
) : PartGizmo(entity, key) {
    override val label: String get() = node.name
    override val canEditTransform: Boolean get() = !SceneConstraintSolver.hasEffectiveConstraint(node)
    override fun local(): Mat4f = node.worldTransform
    override fun parent(): Mat4f = node.parentTransform ?: Mat4f.IDENTITY
    override fun place(relative: TrsTransformF) {
        if (!canEditTransform) return
        write(relative)
    }
}
