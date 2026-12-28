package ru.hollowhorizon.hollowengine.client.models.internal.animations

import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget
import ru.hollowhorizon.hollowengine.client.utils.Axis
import ru.hollowhorizon.hollowengine.client.utils.math.conjugate
import ru.hollowhorizon.hollowengine.client.utils.math.rotateBy
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.animation.NodeTrackProperty.*
import ru.hollowhorizon.hollowengine.common.models.modelRestPose
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngineOrNull
import ru.hollowhorizon.hollowengine.common.utils.math.*
import kotlin.math.abs

internal data class RootMotionOptions(
    val position: Set<Axis> = setOf(Axis.X, Axis.Z),
    val rotation: Set<Axis> = setOf(Axis.Y),
    val compensate: Boolean = true,
)

internal enum class MotionProblem { SOURCE, NO_MOTION, CONFLICT, LOCKED, AMBIGUOUS, PRECISION, CHANGED }

internal class MotionExtractionException(val problem: MotionProblem) : IllegalArgumentException(problem.name)

internal val NodeAnimationTrack.isMotionSource: Boolean
    get() = (property == POSITION || property == ROTATION) && target?.isExternal != true &&
            target?.isScene != true && curves.any(TrackCurve::active)

internal val AnimationAsset.hasSceneMotion: Boolean
    get() = nodes.any { it.target == SceneAddress.scene() && it.curves.any { curve -> curve.hasSource } }

/** Bind only direct authored channels. Nested clips keep their own masks, timing and trajectories. */
internal class RootMotionExtraction(
    private val asset: AnimationAsset,
    private val root: SceneObject,
    imported: List<NodeAnimationTrack>? = null,
) {
    private val tracks = buildMap<SceneObject, MutableList<NodeAnimationTrack>> {
        val lookup = PoseTarget.forHierarchy(root)
        for (track in asset.nodes) {
            if (track.property == ENABLED || track.property == WEIGHTS || track.target?.isExternal == true ||
                track.target?.isScene == true) continue
            val node = when {
                track.target != null -> track.resolveTargetNode(root)
                track.node.isNotBlank() -> lookup.node(track.node)
                else -> root
            } ?: continue
            if (node.spatialScope == null && root.selfAddressOf(node) != null) getOrPut(node, ::mutableListOf).add(track)
        }
    }

    val sources: List<SceneObject> = run {
        val candidates = imported?.toSet()
        tracks.filterValues { group ->
            group.any { it.isMotionSource && (candidates == null || it in candidates) }
        }.keys.sortedBy { root.selfAddressOf(it)?.path?.size }
    }

    fun extract(source: SceneObject, options: RootMotionOptions): AnimationAsset {
        if (root.isRemoved || root.scene.isClosed || source.isRemoved || source !in sources || root.selfAddressOf(source) == null)
            throw MotionExtractionException(MotionProblem.SOURCE)
        if (!asset.duration.isFinite() || asset.duration <= 0f) throw MotionExtractionException(MotionProblem.PRECISION)
        if (options.position.isEmpty() && options.rotation.isEmpty()) throw MotionExtractionException(MotionProblem.NO_MOTION)
        val path = generateSequence(source) { if (it === root) null else it.physicalParent }.toList().asReversed()
        val chain = path.map { node ->
            val rest = node.modelRestPose() ?: root.scene.poseEngineOrNull?.animatedRestPose(node)
                ?: SceneConstraintSolver.unconstrainedPose(node)
            MotionJoint(node, TrsTransformF().set(rest), tracks[node].orEmpty())
        }
        val rig = MotionRig(chain, options)
        val result = rig.extract(asset.duration)
        val nodes = asset.nodes.toMutableList()
        fun writeScene(property: NodeTrackProperty, curves: List<TrackCurve>) {
            if (curves.isEmpty()) return
            val address = SceneAddress.scene()
            val found = nodes.filter { it.target == address && it.property == property }
            val old = found.singleOrNull()
            if (found.size > 1 || old != null && (old.rotationChannels != RotationChannels.XYZ ||
                    old.curves.any { existing -> existing.hasSource && curves.any { it.channel == existing.channel } }))
                throw MotionExtractionException(MotionProblem.CONFLICT)
            if (old?.editing?.locked == true) throw MotionExtractionException(MotionProblem.LOCKED)
            val keep = old?.curves.orEmpty().filter { existing -> curves.none { it.channel == existing.channel } }
            val updated = (old ?: NodeAnimationTrack(property = property, target = address))
                .copy(curves = (keep + curves).sortedBy { it.channel })
            if (old == null) nodes.add(updated) else nodes[nodes.indexOf(old)] = updated
        }
        writeScene(POSITION, result.position)
        writeScene(ROTATION, result.rotation)
        if (options.compensate) {
            fun compensate(property: NodeTrackProperty, curves: List<TrackCurve>?) {
                if (curves == null) return
                val old = rig.anchor.channels[property]
                if (old?.curves == curves && old.rotationChannels == RotationChannels.XYZ) return
                if (old?.editing?.locked == true) throw MotionExtractionException(MotionProblem.LOCKED)
                val template = old ?: NodeAnimationTrack(property = property, target = root.selfAddressOf(rig.anchor.node))
                val next = template.copy(curves = curves, rotationChannels = RotationChannels.XYZ)
                when {
                    old == null -> if (curves.isNotEmpty()) nodes.add(next)
                    curves.isEmpty() -> nodes.remove(old)
                    else -> nodes[nodes.indexOf(old)] = next
                }
            }
            compensate(POSITION, result.localPosition)
            compensate(ROTATION, result.localRotation)
        }
        return asset.copy(nodes = nodes)
    }
}

internal val TrackCurve.active get() = visible && keys.isNotEmpty()

private class MotionJoint(val node: SceneObject, val rest: TrsTransformF, tracks: List<NodeAnimationTrack>) {
    val channels = tracks.associateBy { it.property }
    val curves = tracks.flatMap { it.curves }.filter(TrackCurve::active)

    init {
        if (tracks.any { it.curves.any { curve -> curve.expression.isNotBlank() } }) throw MotionExtractionException(MotionProblem.CONFLICT)
        if (channels.size != tracks.size || tracks.any { track ->
            track.curves.distinctBy { it.channel }.size != track.curves.size
        }) throw MotionExtractionException(MotionProblem.AMBIGUOUS)
        if (curves.any { curve -> curve.keys.any { key ->
            !key.time.isFinite() || !key.value.isFinite() || !key.outTime.isFinite() || !key.inTime.isFinite() ||
                !key.inValue.isFinite() || !key.outValue.isFinite()
        } }) throw MotionExtractionException(MotionProblem.PRECISION)
    }

    fun sample(t: Float): TrsTransformF {
        if (curves.isEmpty()) return rest
        val p = channels[POSITION]
        val r = channels[ROTATION]
        val s = channels[SCALE]
        val translation = when {
            p == null -> rest.translation
            p.absoluteOrigin -> AnimationNla.sampleAbsoluteVec3(p, t, rest.translation)
            else -> rest.translation + p.valueAt(t)
        }
        val rotation = when {
            r == null -> rest.rotation
            r.absoluteOrigin -> eulerRotationXyz(AnimationNla.sampleAbsoluteVec3(r, t, rest.rotation.eulerDegreesXyz()))
            else -> (rest.rotation * r.rotationAt(t)).normed()
        }
        val scale = when {
            s == null -> rest.scale
            s.absoluteOrigin -> AnimationNla.sampleAbsoluteVec3(s, t, rest.scale)
            else -> rest.scale * s.valueAt(t)
        }
        return TrsTransformF().setCompositionOf(translation, rotation, scale)
    }
}

/** Factor a rigid displacement out of the first moving ancestor so sibling bones keep their pose. */
private class MotionRig(val chain: List<MotionJoint>, val options: RootMotionOptions) {
    private val anchorIndex = chain.indexOfFirst { joint ->
        val s = joint.sample(0f).scale
        joint === chain.last() || joint.curves.any(TrackCurve::varies) || s.x <= 0f || s.x != s.y || s.y != s.z
    }
    val anchor = chain[anchorIndex]
    private val parent = MutableMat4f().setIdentity()
    private var basis: QuatF = QuatF.IDENTITY
    private val inverse = MutableMat4f()
    private val source = chain.last()
    private val initial: Frame

    init {
        for (joint in chain.take(anchorIndex)) {
            val fixed = joint.sample(0f)
            parent.mul(fixed.matrixF)
            basis = (basis * fixed.rotation).normed()
        }
        if (!parent.invert(inverse)) throw MotionExtractionException(MotionProblem.PRECISION)
        initial = frame(0f)
    }

    private class Frame(val local: TrsTransformF, val position: Vec3f, val turn: QuatF)

    private fun frame(time: Float): Frame {
        val local = anchor.sample(time)
        val matrix = MutableMat4f().set(parent).mul(local.matrixF)
        var turn = basis * local.rotation
        for (i in anchorIndex + 1..chain.lastIndex) {
            val child = chain[i].sample(time)
            matrix.mul(child.matrixF)
            turn = turn * child.rotation
        }
        return Frame(local, matrix.getTranslation(), turn.normed())
    }

    private fun pose(time: Float, reference: MotionPose?): MotionPose {
        val sample = frame(time)
        val offset = (sample.position - initial.position).project(options.position)
        val angles = (sample.turn * initial.turn.conjugate()).normed()
            .eulerDegreesXyz(reference?.angles ?: Vec3f.ZERO)
        val turn = angles.project(options.rotation)
        if (!options.compensate) return MotionPose(offset, angles, turn, Vec3f.ZERO, Vec3f.ZERO)
        val undo = eulerRotationXyz(turn).conjugate()
        val local = sample.local
        val origin = parent.transform(local.translation, 1f, MutableVec3f())
        val position = inverse.transform((origin - offset).rotateBy(undo), 1f, MutableVec3f())
        val corrected = basis.conjugate() * undo * basis * local.rotation
        val rotation = if (anchor.channels[ROTATION]?.absoluteOrigin == true) corrected
            else anchor.rest.rotation.conjugate() * corrected
        return MotionPose(offset, angles, turn,
            if (anchor.channels[POSITION]?.absoluteOrigin == true) position else position - anchor.rest.translation,
            rotation.normed().eulerDegreesXyz(reference?.localRotation ?: Vec3f.ZERO))
    }

    fun extract(duration: Float): MotionCurves {
        val positions = source.channels[POSITION]
        val rotations = source.channels[ROTATION]
        val aligned = anchor === source && basis.identity()
        val exactPosition = aligned && positions != null
        val activeAngles = rotations?.curves.orEmpty().filter { curve ->
            curve.active && curve.keys.any { it.value != 0f || it.inValue != 0f || it.outValue != 0f }
        }
        val exactRotation = aligned && rotations != null && rotations.rotationChannels == RotationChannels.XYZ &&
            (source.rest.rotation.identity() || rotations.absoluteOrigin && activeAngles.size == 3) &&
            (initial.turn.identity() || activeAngles.size == 1) &&
            activeAngles.all { Axis.entries.getOrNull(it.channel) in options.rotation }
        val samples by lazy(LazyThreadSafetyMode.NONE) {
            MotionBake(chain.flatMap { it.channels.values }, ::pose).sample(duration)
        }
        val p = when {
            options.position.isEmpty() || anchor === source && positions == null -> emptyList()
            exactPosition -> positions.shifted(options.position, parent.m00)
            else -> samples.curves(options.position, MotionPose::offset)
        }
        val r = when {
            options.rotation.isEmpty() || chain.none { ROTATION in it.channels } -> emptyList()
            exactRotation -> rotations.shifted(options.rotation, 1f)
            else -> samples.curves(options.rotation, MotionPose::turn)
        }
        if (p.isEmpty() && r.isEmpty()) throw MotionExtractionException(MotionProblem.NO_MOTION)
        if (!options.compensate) return MotionCurves(p, r)
        val localPosition = when {
            exactPosition && r.isEmpty() -> positions.withoutMotion(p)
            else -> samples.residual(anchor.channels[POSITION], anchor.rest.translation, MotionPose::localPosition)
        }
        val localRotation = when {
            r.isEmpty() -> null
            exactRotation -> rotations.withoutMotion(r)
            else -> samples.residual(anchor.channels[ROTATION], anchor.rest.rotation.eulerDegreesXyz(), MotionPose::localRotation)
        }
        return MotionCurves(p, r, localPosition, localRotation)
    }

    private fun QuatF.identity() = abs(x) < 1e-6f && abs(y) < 1e-6f && abs(z) < 1e-6f
}

internal data class MotionCurves(
    val position: List<TrackCurve>, val rotation: List<TrackCurve>,
    val localPosition: List<TrackCurve>? = null, val localRotation: List<TrackCurve>? = null,
)
