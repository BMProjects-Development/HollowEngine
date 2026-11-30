package ru.hollowhorizon.hollowengine.client.models.internal.weld

import ru.hollowhorizon.hollowengine.client.models.internal.v2.MeshSurface
import ru.hollowhorizon.hollowengine.client.models.internal.v2.meshSurfaces
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.math.*
import kotlin.math.*

private const val AXIS_EPSILON = 1e-4f
private const val ANGLE_EPSILON = 1e-4f
private const val MAX_ARC_HALF_ANGLE = 1.45f

/** Geometric description of one welded joint in the owning mesh's local rest space. */
internal data class ResolvedWeldJoint(
    val otherBone: SceneObject,
    val ownerRestModel: Mat4f,
    val invOtherRestModel: Mat4f,
    val pivotLocal: Vec3f,
    val seamAxis: Vec3f,
    val seamCoord: Float,
    val faceMin: Float,
    val faceMax: Float,
    val zoneLength: Float,
) {
    val ownLength: Float get() = (seamCoord - faceMin).coerceAtLeast(AXIS_EPSILON)
}

/** One active weld specification paired with its resolved joint geometry and joint index range. */
internal data class WeldBinding(
    val spec: MeshWeldSpec,
    val joint: ResolvedWeldJoint,
    val firstJointIndex: Int,
) {
    val jointCount: Int
        get() = when (spec.mode) {
            MeshWeldMode.SHARP -> 1
            MeshWeldMode.SMOOTH -> spec.segments
        }
}

internal object WeldJointResolver {
    fun resolve(
        owner: SceneObject,
        targetBone: SceneObject,
        ownerPositions: Array<Vec3f>,
        spec: MeshWeldSpec,
    ): ResolvedWeldJoint? {
        if (owner === targetBone || ownerPositions.isEmpty()) return null

        val ownerBounds = boundsOf(ownerPositions) ?: return null
        val (_, otherBone, pivotModel) = resolveBonePair(owner, targetBone)

        val ownerRestModel = owner.bindModelMatrix()
        val otherRestModel = otherBone.bindModelMatrix()
        val invOwnerRest = MutableMat4f()
        if (!ownerRestModel.invert(invOwnerRest)) return null
        val invOtherRest = MutableMat4f()
        if (!otherRestModel.invert(invOtherRest)) return null

        val rawPivotLocal = invOwnerRest.transform(pivotModel, 1f, MutableVec3f())
        val neighborBounds = collectNeighborBoundsInOwner(owner, targetBone, otherBone, ownerBounds, invOwnerRest)

        val seamAxis = detectSeamAxis(ownerBounds, rawPivotLocal, neighborBounds)
        var faceMin = Float.POSITIVE_INFINITY
        var faceMax = Float.NEGATIVE_INFINITY
        for (p in ownerPositions) {
            val d = p dot seamAxis
            if (d < faceMin) faceMin = d
            if (d > faceMax) faceMax = d
        }

        val seamCoord = computeCommonSeamCoord(faceMin, faceMax, rawPivotLocal dot seamAxis, neighborBounds, seamAxis)
        val pivotCoord = rawPivotLocal dot seamAxis
        val shift = seamCoord - pivotCoord
        val pivotLocal = Vec3f(
            rawPivotLocal.x + shift * seamAxis.x,
            rawPivotLocal.y + shift * seamAxis.y,
            rawPivotLocal.z + shift * seamAxis.z,
        )

        val ownLength = (seamCoord - faceMin).coerceAtLeast(AXIS_EPSILON)
        val otherLength = neighborBounds?.let { maxProjection(it, seamAxis) - seamCoord }?.takeIf { it > AXIS_EPSILON }
        val sharedLength = if (otherLength != null) min(ownLength, otherLength) else ownLength
        val zoneLength = (sharedLength * spec.smoothness).coerceIn(AXIS_EPSILON, ownLength)

        return ResolvedWeldJoint(
            otherBone = otherBone,
            ownerRestModel = ownerRestModel,
            invOtherRestModel = invOtherRest,
            pivotLocal = pivotLocal,
            seamAxis = seamAxis,
            seamCoord = seamCoord,
            faceMin = faceMin,
            faceMax = faceMax,
            zoneLength = zoneLength,
        )
    }

    private fun computeCommonSeamCoord(
        faceMin: Float,
        faceMax: Float,
        pivotCoord: Float,
        neighborBounds: Bounds3f?,
        seamAxis: Vec3f,
    ): Float {
        if (neighborBounds != null) {
            val otherFace = minProjection(neighborBounds, seamAxis)
            val average = (faceMax + otherFace) * 0.5f
            if (average > faceMin + AXIS_EPSILON) return average
        }
        val rawLength = (faceMax - faceMin).coerceAtLeast(AXIS_EPSILON)
        return if (abs(pivotCoord - faceMax) <= rawLength * 0.5f && pivotCoord > faceMin + AXIS_EPSILON) {
            pivotCoord
        } else {
            faceMax
        }
    }

    private data class BonePair(val ownBone: SceneObject, val otherBone: SceneObject, val pivotModel: Vec3f)

    private fun resolveBonePair(owner: SceneObject, targetBone: SceneObject): BonePair {
        val ownerChain = ancestorChain(owner)
        val targetChain = ancestorChain(targetBone)
        var commonDepth = 0
        while (commonDepth < ownerChain.size && commonDepth < targetChain.size && ownerChain[commonDepth] === targetChain[commonDepth]) {
            commonDepth++
        }

        if (commonDepth > 0) {
            val lca = ownerChain[commonDepth - 1]
            val ownerBranch = ownerChain.getOrNull(commonDepth)
            val targetBranch = targetChain.getOrNull(commonDepth)

            if (targetBranch == null && ownerBranch != null) {
                return BonePair(
                    ownBone = ownerBranch,
                    otherBone = lca,
                    pivotModel = ownerBranch.bindModelMatrix().getTranslation(),
                )
            }
            if (ownerBranch == null && targetBranch != null) {
                return BonePair(
                    ownBone = lca,
                    otherBone = targetBranch,
                    pivotModel = targetBranch.bindModelMatrix().getTranslation(),
                )
            }
            if (ownerBranch != null && targetBranch != null) {
                val ownerIsLeafMesh = ownerBranch === owner && owner.children.isEmpty()
                val targetIsLeafMesh = targetBranch === targetBone && targetBone.children.isEmpty()
                return when {
                    ownerIsLeafMesh && !targetIsLeafMesh -> BonePair(
                        ownBone = lca,
                        otherBone = targetBranch,
                        pivotModel = targetBranch.bindModelMatrix().getTranslation(),
                    )

                    !ownerIsLeafMesh && targetIsLeafMesh -> BonePair(
                        ownBone = ownerBranch,
                        otherBone = lca,
                        pivotModel = ownerBranch.bindModelMatrix().getTranslation(),
                    )

                    else -> BonePair(
                        ownBone = ownerBranch,
                        otherBone = targetBranch,
                        pivotModel = targetBranch.bindModelMatrix().getTranslation(),
                    )
                }
            }
        }

        return BonePair(
            ownBone = owner.poseParent ?: owner,
            otherBone = targetBone,
            pivotModel = targetBone.bindModelMatrix().getTranslation(),
        )
    }

    private fun ancestorChain(node: SceneObject): List<SceneObject> {
        val chain = ArrayList<SceneObject>()
        var current: SceneObject? = node
        while (current != null) {
            chain += current
            current = current.poseParent ?: current.parent
        }
        chain.reverse()
        return chain
    }

    private fun directChildToward(ancestor: SceneObject, descendant: SceneObject): SceneObject? {
        var current: SceneObject? = descendant
        var prev: SceneObject? = null
        while (current != null) {
            if (current === ancestor) return prev
            prev = current
            current = current.poseParent ?: current.parent
        }
        return null
    }

    private fun collectNeighborBoundsInOwner(
        owner: SceneObject,
        targetBone: SceneObject,
        otherBone: SceneObject,
        ownerBounds: Bounds3f,
        invOwnerRest: Mat4f,
    ): Bounds3f? {
        val excludedChild = directChildToward(ancestor = otherBone, descendant = owner)
        val candidates = ArrayList<SceneObject>()
        if (targetBone !== owner && targetBone.meshSurfaces().isNotEmpty()) {
            candidates += targetBone
        } else {
            if (otherBone !== owner && otherBone.meshSurfaces().isNotEmpty()) candidates += otherBone
            for (child in otherBone.children) {
                if (child === owner || child === excludedChild) continue
                if (child.meshSurfaces().isNotEmpty()) candidates += child
            }
        }
        if (candidates.isEmpty()) return null

        val ownerVolume = (ownerBounds.size.x * ownerBounds.size.y * ownerBounds.size.z).coerceAtLeast(1e-6f)
        val toOwner = MutableMat4f()
        var bestBounds: Bounds3f? = null
        var bestDiff = Float.POSITIVE_INFINITY

        for (node in candidates) {
            val surfaces = node.meshSurfaces()
            if (surfaces.isEmpty()) continue
            toOwner.set(invOwnerRest).mul(node.bindModelMatrix())
            val builder = BoundsBuilder()
            var hasAny = false
            for (surface in surfaces) {
                val local = surface.primitive.localBounds ?: continue
                builder.include(local, toOwner)
                hasAny = true
            }
            if (!hasAny) continue
            val candidate = builder.build() ?: continue
            val vol = (candidate.size.x * candidate.size.y * candidate.size.z).coerceAtLeast(1e-6f)
            val diff = abs(vol - ownerVolume)
            if (diff < bestDiff) {
                bestDiff = diff
                bestBounds = candidate
            }
        }
        return bestBounds
    }

    private fun detectSeamAxis(ownerBounds: Bounds3f, pivotLocal: Vec3f, neighborBounds: Bounds3f?): Vec3f {
        val center = ownerBounds.center
        val half = Vec3f(
            (ownerBounds.size.x * 0.5f).coerceAtLeast(AXIS_EPSILON),
            (ownerBounds.size.y * 0.5f).coerceAtLeast(AXIS_EPSILON),
            (ownerBounds.size.z * 0.5f).coerceAtLeast(AXIS_EPSILON),
        )

        val neighborDelta = neighborBounds?.let {
            Vec3f(it.center.x - center.x, it.center.y - center.y, it.center.z - center.z)
        }
        val neighborScores = neighborDelta?.let {
            floatArrayOf(abs(it.x) / half.x, abs(it.y) / half.y, abs(it.z) / half.z)
        }

        val pivotDelta = Vec3f(pivotLocal.x - center.x, pivotLocal.y - center.y, pivotLocal.z - center.z)
        val pivotScores = floatArrayOf(
            abs(pivotDelta.x) / half.x,
            abs(pivotDelta.y) / half.y,
            abs(pivotDelta.z) / half.z,
        )

        val primaryScores = neighborScores ?: pivotScores
        val secondaryScores = if (neighborScores != null) pivotScores else null
        val axis = pickDominantAxis(primaryScores, secondaryScores)

        val neighborOnAxis = neighborDelta?.let { axisComponent(it, axis) } ?: 0f
        val pivotOnAxis = axisComponent(pivotDelta, axis)
        val rawSign = when {
            abs(neighborOnAxis) > AXIS_EPSILON -> neighborOnAxis
            abs(pivotOnAxis) > AXIS_EPSILON -> pivotOnAxis
            else -> -1f
        }
        val sign = if (rawSign >= 0f) 1f else -1f
        return when (axis) {
            0 -> Vec3f(sign, 0f, 0f)
            1 -> Vec3f(0f, sign, 0f)
            else -> Vec3f(0f, 0f, sign)
        }
    }

    private fun pickDominantAxis(primary: FloatArray, secondary: FloatArray?): Int {
        var best = 0
        var second = 1
        if (primary[1] > primary[0]) {
            best = 1
            second = 0
        }
        if (primary[2] > primary[best]) {
            second = best
            best = 2
        } else if (primary[2] > primary[second]) {
            second = 2
        }

        if (secondary != null && (primary[best] < AXIS_EPSILON || primary[best] - primary[second] < 0.05f)) {
            var secBest = 0
            if (secondary[1] > secondary[secBest]) secBest = 1
            if (secondary[2] > secondary[secBest]) secBest = 2
            if (secondary[secBest] > AXIS_EPSILON) return secBest
        }
        return best
    }

    private fun minProjection(bounds: Bounds3f, axis: Vec3f): Float {
        val x = if (axis.x >= 0f) bounds.min.x else bounds.max.x
        val y = if (axis.y >= 0f) bounds.min.y else bounds.max.y
        val z = if (axis.z >= 0f) bounds.min.z else bounds.max.z
        return x * axis.x + y * axis.y + z * axis.z
    }

    private fun maxProjection(bounds: Bounds3f, axis: Vec3f): Float {
        val x = if (axis.x >= 0f) bounds.max.x else bounds.min.x
        val y = if (axis.y >= 0f) bounds.max.y else bounds.min.y
        val z = if (axis.z >= 0f) bounds.max.z else bounds.min.z
        return x * axis.x + y * axis.y + z * axis.z
    }

    private fun axisComponent(v: Vec3f, axis: Int): Float = when (axis) {
        0 -> v.x
        1 -> v.y
        else -> v.z
    }

    private fun boundsOf(positions: Array<Vec3f>): Bounds3f? {
        if (positions.isEmpty()) return null
        val builder = BoundsBuilder()
        for (p in positions) builder.include(p)
        return builder.build()
    }

    private fun SceneObject.bindModelMatrix(): Mat4f {
        val bind = modelSource?.restTransform ?: restTransform
        val above = poseParent ?: return bind.matrixF
        return above.bindModelMatrix().mul(bind.matrixF, MutableMat4f())
    }
}

internal class WeldPoseEvaluator(
    private val bindings: List<WeldBinding>,
    totalJoints: Int,
) {
    private val matrices: Array<Mat4f> = Array(totalJoints) { MutableMat4f() }

    private val invOwnerWorld = MutableMat4f()
    private val relative = MutableMat4f()
    private val relativeRot = MutableQuatF()
    private val halfRot = MutableQuatF()
    private val ringRot = MutableQuatF()
    private val rotMat = MutableMat4f()
    private val scaleMat = MutableMat4f()
    private val tmpMat = MutableMat4f()
    private val transformedPivot = MutableVec3f()
    private val pivotDelta = MutableVec3f()
    private val rotatedAxis = MutableVec3f()
    private val bendDir = MutableVec3f()
    private val bisectorDir = MutableVec3f()
    private val ringCenter = MutableVec3f()
    private val restRingPos = MutableVec3f()

    fun compute(surface: MeshSurface): Array<Mat4f> {
        (matrices[0] as MutableMat4f).setIdentity()
        if (!surface.matrix.invert(invOwnerWorld)) {
            for (i in 1 until matrices.size) (matrices[i] as MutableMat4f).setIdentity()
            return matrices
        }

        for (binding in bindings) {
            val joint = binding.joint
            relative.set(invOwnerWorld).mul(joint.otherBone.worldTransform).mul(joint.invOtherRestModel)
                .mul(joint.ownerRestModel)

            relative.getRotation(relativeRot)
            relativeRot.norm()
            if (relativeRot.w < 0f) {
                relativeRot.set(-relativeRot.x, -relativeRot.y, -relativeRot.z, -relativeRot.w)
            }

            relative.transform(joint.pivotLocal, 1f, transformedPivot)
            pivotDelta.set(
                transformedPivot.x - joint.pivotLocal.x,
                transformedPivot.y - joint.pivotLocal.y,
                transformedPivot.z - joint.pivotLocal.z,
            )

            QuatF.IDENTITY.mix(relativeRot, 0.5f, halfRot)
            halfRot.norm()

            rotateByQuat(joint.seamAxis, relativeRot, rotatedAxis)
            val cosTheta = (joint.seamAxis dot rotatedAxis).coerceIn(-1f, 1f)
            val thetaBend = acos(cosTheta)

            when (binding.spec.mode) {
                MeshWeldMode.SHARP -> computeSharp(binding, thetaBend)
                MeshWeldMode.SMOOTH -> computeSmooth(binding, thetaBend)
            }
        }
        return matrices
    }

    private fun computeSharp(binding: WeldBinding, thetaBend: Float) {
        val joint = binding.joint
        val dst = matrices[binding.firstJointIndex] as MutableMat4f
        val tx = joint.pivotLocal.x + 0.5f * pivotDelta.x
        val ty = joint.pivotLocal.y + 0.5f * pivotDelta.y
        val tz = joint.pivotLocal.z + 0.5f * pivotDelta.z

        rotMat.setIdentity().rotate(halfRot)

        if (thetaBend < ANGLE_EPSILON) {
            dst.setIdentity().translate(tx, ty, tz).mul(rotMat)
                .translate(-joint.pivotLocal.x, -joint.pivotLocal.y, -joint.pivotLocal.z).transpose()
            return
        }

        bisectorDir.set(
            rotatedAxis.x - joint.seamAxis.x,
            rotatedAxis.y - joint.seamAxis.y,
            rotatedAxis.z - joint.seamAxis.z,
        )
        val lenSq = bisectorDir.sqrLength()
        if (lenSq < ANGLE_EPSILON * ANGLE_EPSILON) {
            dst.setIdentity().translate(tx, ty, tz).mul(rotMat)
                .translate(-joint.pivotLocal.x, -joint.pivotLocal.y, -joint.pivotLocal.z).transpose()
            return
        }
        bisectorDir.norm()

        val halfAngle = thetaBend * 0.5f
        val cosHalf = cos(halfAngle).coerceAtLeast(1e-4f)
        val miterScale = min(1f / cosHalf, binding.spec.miterLimit)
        setAxisScaleMatrix(scaleMat, bisectorDir, miterScale)

        tmpMat.set(scaleMat).mul(rotMat)
        dst.setIdentity().translate(tx, ty, tz).mul(tmpMat)
            .translate(-joint.pivotLocal.x, -joint.pivotLocal.y, -joint.pivotLocal.z).transpose()
    }

    private fun computeSmooth(binding: WeldBinding, thetaBend: Float) {
        val joint = binding.joint
        val segments = binding.spec.segments
        val axis = joint.seamAxis
        val zone = joint.zoneLength

        val hasBend = if (thetaBend >= ANGLE_EPSILON) {
            val dot = rotatedAxis dot axis
            bendDir.set(
                rotatedAxis.x - dot * axis.x,
                rotatedAxis.y - dot * axis.y,
                rotatedAxis.z - dot * axis.z,
            )
            val sq = bendDir.sqrLength()
            if (sq >= ANGLE_EPSILON * ANGLE_EPSILON) {
                bendDir.norm()
                true
            } else false
        } else false

        val halfAngle = (thetaBend * 0.5f).coerceAtMost(MAX_ARC_HALF_ANGLE)
        val arcRadius = if (hasBend) zone / tan(halfAngle).coerceAtLeast(ANGLE_EPSILON) else 0f

        for (k in 0 until segments) {
            val t = 1f - k.toFloat() / segments.toFloat()
            val s = -(1f - t) * zone

            QuatF.IDENTITY.mix(halfRot, t, ringRot)
            ringRot.norm()
            rotMat.setIdentity().rotate(ringRot)

            restRingPos.set(
                joint.pivotLocal.x + s * axis.x,
                joint.pivotLocal.y + s * axis.y,
                joint.pivotLocal.z + s * axis.z,
            )

            if (!hasBend) {
                ringCenter.set(
                    restRingPos.x + 0.5f * t * pivotDelta.x,
                    restRingPos.y + 0.5f * t * pivotDelta.y,
                    restRingPos.z + 0.5f * t * pivotDelta.z,
                )
            } else {
                val phi = t * halfAngle
                val alongAxis = -zone + arcRadius * sin(phi)
                val alongBend = arcRadius * (1f - cos(phi))
                ringCenter.set(
                    joint.pivotLocal.x + alongAxis * axis.x + alongBend * bendDir.x + 0.5f * t * pivotDelta.x,
                    joint.pivotLocal.y + alongAxis * axis.y + alongBend * bendDir.y + 0.5f * t * pivotDelta.y,
                    joint.pivotLocal.z + alongAxis * axis.z + alongBend * bendDir.z + 0.5f * t * pivotDelta.z,
                )
            }

            val dst = matrices[binding.firstJointIndex + k] as MutableMat4f
            dst.setIdentity().translate(ringCenter.x, ringCenter.y, ringCenter.z).mul(rotMat)
                .translate(-restRingPos.x, -restRingPos.y, -restRingPos.z).transpose()
        }
    }

    private fun setAxisScaleMatrix(dst: MutableMat4f, axis: Vec3f, scale: Float) {
        val d = scale - 1f
        val xx = d * axis.x * axis.x
        val xy = d * axis.x * axis.y
        val xz = d * axis.x * axis.z
        val yy = d * axis.y * axis.y
        val yz = d * axis.y * axis.z
        val zz = d * axis.z * axis.z
        dst.setIdentity()
        dst.m00 = 1f + xx; dst.m01 = xy; dst.m02 = xz
        dst.m10 = xy; dst.m11 = 1f + yy; dst.m12 = yz
        dst.m20 = xz; dst.m21 = yz; dst.m22 = 1f + zz
    }

    private fun rotateByQuat(v: Vec3f, q: QuatF, out: MutableVec3f) {
        val tx = 2f * (q.y * v.z - q.z * v.y)
        val ty = 2f * (q.z * v.x - q.x * v.z)
        val tz = 2f * (q.x * v.y - q.y * v.x)
        out.set(
            v.x + q.w * tx + (q.y * tz - q.z * ty),
            v.y + q.w * ty + (q.z * tx - q.x * tz),
            v.z + q.w * tz + (q.x * ty - q.y * tx),
        )
    }
}
