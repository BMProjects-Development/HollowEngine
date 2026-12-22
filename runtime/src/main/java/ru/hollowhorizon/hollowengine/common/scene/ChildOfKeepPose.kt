package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.common.models.modelRestPose
import ru.hollowhorizon.hollowengine.client.utils.math.conjugate
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngineOrNull
import ru.hollowhorizon.hollowengine.common.utils.math.*
import java.util.*
import kotlin.math.abs

/** Rest-relative node animation deltas matching [ru.hollowhorizon.hollowengine.common.animation.NodeTrackProperty]. */
data class RestRelativePoseOffset(
    val position: Vec3f,
    val rotationEulerDeg: Vec3f,
    val scale: Vec3f,
)

/**
 * Pure math helpers for attaching/detaching a [ChildOf] constraint while keeping [SceneObject.worldTransform]
 * visually invariant (both same-scene and cross-scene via [SceneObject.resolveAddressInOwnSpace]).
 */
object ChildOfKeepPose {
    private const val MIN_SCALE = 1e-4f

    /**
     * Computes a [ChildOf] targeting [targetAddress] whose local offsets reproduce [node]'s current
     * [SceneObject.worldTransform] identically: `targetWorld * localOffsetMatrix == node.worldTransform`.
     * Returns `null` if [targetAddress] cannot be resolved or has a singular transform.
     */
    fun computeAttachOffsets(node: SceneObject, targetAddress: SceneAddress): ChildOf? {
        if (node.isRemoved || node.scene.isClosed) return null
        val (_, targetWorld) = node.resolveAddressInOwnSpace(targetAddress) ?: return null
        val invTarget = MutableMat4f()
        if (!targetWorld.invert(invTarget)) return null

        val offsetMatrix = invTarget.mul(node.worldTransform)
        val t = MutableVec3f()
        val r = MutableQuatF()
        val s = MutableVec3f()
        offsetMatrix.decompose(t, r, s)

        val safeT = sanitizeVector(t, Vec3f.ZERO)
        val safeR = sanitizeRotation(r).eulerDegreesXyz()
        val safeS = sanitizeScale(s)
        return ChildOf(
            target = targetAddress,
            positionOffset = safeT,
            rotationOffset = safeR,
            scaleOffset = safeS,
        )
    }

    /**
     * Computes the local [TrsTransformF] that reproduces [node]'s current [SceneObject.worldTransform]
     * directly under its physical parent (or scene root transform) once its [ChildOf] constraint is disabled.
     * Returns `null` if the physical parent's world transform is singular.
     */
    fun computeDetachLocalTransform(node: SceneObject): TrsTransformF? {
        if (node.isRemoved || node.scene.isClosed) return null
        val parentWorld = node.parentTransform
        val desiredLocal = if (parentWorld != null) {
            val invParent = MutableMat4f()
            if (!parentWorld.invert(invParent)) return null
            invParent.mul(node.worldTransform)
        } else {
            MutableMat4f().set(node.worldTransform)
        }

        val t = MutableVec3f()
        val r = MutableQuatF()
        val s = MutableVec3f()
        desiredLocal.decompose(t, r, s)

        val safeT = sanitizeVector(t, Vec3f.ZERO)
        val safeR = sanitizeRotation(r)
        val safeS = sanitizeScale(s)
        return TrsTransformF().apply { setCompositionOf(safeT, safeR, safeS) }
    }

    /**
     * Converts [desiredLocal] into rest-relative animation track offsets (`position`, Euler XYZ degrees `rotation`,
     * multiplicative `scale`) relative to [restTransform] (before the constraint was applied).
     */
    fun computeRestRelativeOffset(
        node: SceneObject,
        desiredLocal: TrsTransformF,
        restTransform: TrsTransformF = node.modelRestPose()
            ?: node.scene.poseEngineOrNull?.animatedRestPose(node)
            ?: SceneConstraintSolver.unconstrainedPose(node),
    ): RestRelativePoseOffset {
        val posDelta = Vec3f(
            desiredLocal.translation.x - restTransform.translation.x,
            desiredLocal.translation.y - restTransform.translation.y,
            desiredLocal.translation.z - restTransform.translation.z,
        )
        val rotDelta = MutableQuatF(restTransform.rotation).invert().mul(desiredLocal.rotation).norm()
        val scaleRatio = Vec3f(
            safeDivide(desiredLocal.scale.x, restTransform.scale.x),
            safeDivide(desiredLocal.scale.y, restTransform.scale.y),
            safeDivide(desiredLocal.scale.z, restTransform.scale.z),
        )
        return RestRelativePoseOffset(
            position = sanitizeVector(posDelta, Vec3f.ZERO),
            rotationEulerDeg = sanitizeVector(rotDelta.eulerDegreesXyz(), Vec3f.ZERO),
            scale = sanitizeScale(scaleRatio),
        )
    }

    /**
     * Non-animated scene edit: computes offsets for [targetAddress], updates [ChildOf] component [componentId],
     * enables it, and re-evaluates scene constraints. Returns the updated [ChildOf] or `null` if attach failed.
     */
    fun applyAttachKeepingPose(node: SceneObject, componentId: UUID, targetAddress: SceneAddress): ChildOf? {
        val computed = computeAttachOffsets(node, targetAddress) ?: return null
        node.setComponent(componentId, computed)
        node.setComponentEnabled(componentId, true)
        SceneConstraintSolver.evaluate(node)
        return computed
    }

    /** Rigid host offset. Target scale affects the grip position but never resizes the body. */
    fun computeAttachOffsets(scene: Scene, targetAddress: SceneAddress): ChildOf? {
        val target = scene.resolveOwner(targetAddress) as? SceneObject ?: return null
        if (target.scene === scene || !target.isActive || target.spatialScope != null) return null
        val base = scene.context.worldSpace()
        val preview = scene.transformParent as? SceneMotionPreview
        val current = if (preview == null) base else SceneWorldSpace(
            base.toWorld(preview.matrix.getTranslation()), (base.rotation * preview.matrix.getRotation()).normed(),
        )
        val space = target.scene.context.worldSpace()
        val inverse = MutableMat4f()
        if (!target.worldTransform.invert(inverse)) return null
        val position = inverse.mul(space.matrixFrom(current)).getTranslation()
        if (!position.x.isFinite() || !position.y.isFinite() || !position.z.isFinite()) return null
        val turn = (space.rotation * target.worldTransform.getRotation()).normed()
        return ChildOf(targetAddress, position, (turn.conjugate() * current.rotation).normed().eulerDegreesXyz())
    }

    /** Replacing a target samples the actual accepted pose, including any previous constraint. */
    fun applyAttachKeepingPose(
        scene: Scene, componentId: UUID, targetAddress: SceneAddress, collision: SceneCollision? = null,
    ): ChildOf? {
        val previous = scene.component(componentId)
        if (previous != null && previous !is ChildOf) return null
        val computed = computeAttachOffsets(scene, targetAddress) ?: return null
        computed.collision = collision ?: (previous as? ChildOf)?.collision ?: SceneCollision.RESPECT
        if (previous is ChildOf) {
            scene.setComponent(componentId, computed)
            scene.setComponentEnabled(componentId, true)
        } else scene.attach(computed, componentId)
        return computed
    }

    /** The body is already at its accepted placement. Releasing it must not apply the offset twice. */
    fun applyDetachKeepingPose(scene: Scene, componentId: UUID, remove: Boolean = false): Boolean {
        if (scene.isClosed || scene.component(componentId) !is ChildOf) return false
        if (remove) scene.detach(componentId) else scene.setComponentEnabled(componentId, false)
        scene.keepPlacement(componentId)
        return true
    }

    /**
     * Non-animated scene edit: bakes [node]'s current world pose into `localTransform`
     * and disables [ChildOf] component [componentId]. Returns the baked local transform or `null` on failure.
     */
    fun applyDetachKeepingPose(node: SceneObject, componentId: UUID): TrsTransformF? {
        val baked = computeDetachLocalTransform(node) ?: return null
        node.setComponentEnabled(componentId, false)
        node.localTransform.set(baked)
        SceneConstraintSolver.evaluate(node)
        return baked
    }

    private fun safeDivide(numerator: Float, denominator: Float): Float =
        if (!denominator.isFinite() || abs(denominator) < MIN_SCALE) 1f else numerator / denominator

    private fun sanitizeVector(v: Vec3f, fallback: Vec3f): Vec3f =
        if (v.x.isFinite() && v.y.isFinite() && v.z.isFinite()) Vec3f(v.x, v.y, v.z) else fallback

    private fun sanitizeRotation(q: QuatF): QuatF {
        if (!q.x.isFinite() || !q.y.isFinite() || !q.z.isFinite() || !q.w.isFinite()) return QuatF.IDENTITY
        val lenSq = q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w
        return if (lenSq < 1e-10f) QuatF.IDENTITY else q.normed()
    }

    private fun sanitizeScale(v: Vec3f): Vec3f = Vec3f(
        clampAxisScale(v.x),
        clampAxisScale(v.y),
        clampAxisScale(v.z),
    )

    private fun clampAxisScale(value: Float): Float = when {
        !value.isFinite() -> 1f
        abs(value) < MIN_SCALE -> if (value < 0f) -MIN_SCALE else MIN_SCALE
        else -> value
    }
}
