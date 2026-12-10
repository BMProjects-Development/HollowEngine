package ru.hollowhorizon.hollowengine.common.scene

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
        val parentWorld = node.physicalParent?.worldTransform ?: node.scene.transformParent?.matrix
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
     * multiplicative `scale`) relative to [restTransform] (defaulting to [node]'s persisted or base transform).
     */
    fun computeRestRelativeOffset(
        node: SceneObject,
        desiredLocal: TrsTransformF,
        restTransform: TrsTransformF = node.persistedTransformOrNull ?: node.baseTransform(),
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
        node.setComponent(componentId, computed, persist = true)
        node.setComponentEnabled(componentId, true, persist = true)
        SceneConstraintSolver.evaluate(node)
        return computed
    }

    /**
     * Splits a root-level [baked] transform into the physical world translation offset (`baked.translation`)
     * and the remaining local root transform (`translation = Vec3f.ZERO`, preserving `rotation` and `scale`).
     */
    fun splitRootWorldRelocation(baked: TrsTransformF): Pair<Vec3f, TrsTransformF> {
        val delta = Vec3f(baked.translation)
        val localRemaining = TrsTransformF().apply {
            setCompositionOf(Vec3f.ZERO, QuatF(baked.rotation), Vec3f(baked.scale))
        }
        return delta to localRemaining
    }

    /**
     * Non-animated scene edit: bakes [node]'s current world pose into `persistedTransform` (and `localTransform`)
     * and disables [ChildOf] component [componentId]. Returns the baked local transform or `null` on failure.
     */
    fun applyDetachKeepingPose(node: SceneObject, componentId: UUID): TrsTransformF? {
        val baked = computeDetachLocalTransform(node) ?: return null
        node.setComponentEnabled(componentId, false, persist = true)
        node.persistedTransform.set(baked)
        node.localTransform.set(baked)
        SceneConstraintSolver.evaluate(node)
        return baked
    }

    /**
     * Detaches [ChildOf] component [componentId] on a root host node (`WorldObjectEntity.sceneObject`) by moving
     * the physical host entity via [relocateHost] by the baked translation delta and keeping only rotation/scale
     * on `root.persistedTransform` (clearing persisted transform when identity).
     */
    fun applyRootDetachRelocatingHost(
        root: SceneObject,
        componentId: UUID,
        remove: Boolean = false,
        relocateHost: (Vec3f) -> Unit,
    ): TrsTransformF? {
        val baked = computeDetachLocalTransform(root) ?: return null
        val (translationDelta, localRemaining) = splitRootWorldRelocation(baked)
        if (remove) {
            root.detach(componentId)
        } else {
            root.setComponentEnabled(componentId, false, persist = true)
        }
        if (localRemaining.hasIdentityPose()) {
            root.resetPersistedTransform()
        } else {
            root.persistedTransform.set(localRemaining)
        }
        root.localTransform.set(localRemaining)
        relocateHost(translationDelta)
        if (!root.isRemoved && !root.scene.isClosed) {
            SceneConstraintSolver.evaluate(root)
        }
        return localRemaining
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
