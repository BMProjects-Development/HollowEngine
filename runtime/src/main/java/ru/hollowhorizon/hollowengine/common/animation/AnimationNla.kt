package ru.hollowhorizon.hollowengine.common.animation

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import ru.hollowhorizon.hollowengine.client.models.bedrock.BedrockContext
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimationPose
import ru.hollowhorizon.hollowengine.client.models.internal.animator.BonePose
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.utils.math.conjugate
import ru.hollowhorizon.hollowengine.common.models.AnimationPlayMode
import ru.hollowhorizon.hollowengine.common.models.BoneMask
import ru.hollowhorizon.hollowengine.common.models.LayerBlendMode
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.pose.ScenePoseModel
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngineOrNull
import ru.hollowhorizon.hollowengine.common.utils.math.*
import java.util.*
import kotlin.math.min

/**
 * One nested animation clip placed on an NLA row inside an [AnimationAsset].
 */
@Serializable
data class AnimationClipPlacement(
    val id: String = UUID.randomUUID().toString(),
    val clip: String,
    override val target: SceneAddress? = null,
    val row: Int = 0,
    val start: Float = 0f,
    val length: Float = 1f,
    val trimIn: Float = 0f,
    val speed: Float = 1f,
    val playMode: AnimationPlayMode = AnimationPlayMode.Loop,
    val blendMode: LayerBlendMode = LayerBlendMode.Override,
    val mask: BoneMask = BoneMask.full(),
    val weight: Float = 1f,
    val fadeIn: Float = 0f,
    val fadeOut: Float = 0f,
    val weightCurve: List<CurveKey> = emptyList(),
    /** Mix the authored channels before converting Euler angles to a pose. */
    val channelOverride: Boolean = false,
) : AnimationTarget {
    @Transient
    internal var boundClip: AnimationClip? = null
        private set

    internal fun bound(address: SceneAddress?, resolved: AnimationClip) =
        copy(target = address).also { it.boundClip = resolved }

    internal fun resolveClip(target: PoseTarget?, client: Boolean): AnimationClip? = boundClip ?: when {
        target != null -> target.resolveAnimation(clip, client)
        else -> ModelAnimations.resolve(clip, model = null, client = client)
    }

    val end: Float get() = start + length
    internal fun elapsedAt(time: Float) = trimIn.coerceAtLeast(0f) + (time - start).coerceAtLeast(0f) * safeSpeed
    val safeSpeed: Float get() = speed.coerceIn(MIN_SPEED, MAX_SPEED)

    /**
     * Maps parent timeline [time] into the referenced clip's local `[0..sourceDuration]` clock according
     * to [trimIn], [speed], and [playMode]. Returns `null` when the placement does not cover [time] or when
     * a [AnimationPlayMode.Once] clip has already run past [sourceDuration].
     */
    fun localTimeAt(time: Float, sourceDuration: Float): Float? {
        if (length <= DURATION_EPSILON || time < start - TIME_EPSILON || time > end + TIME_EPSILON) return null
        val offset = (time - start).coerceAtLeast(0f)
        val raw = elapsedAt(time)
        if (sourceDuration <= DURATION_EPSILON) return 0f
        return when (playMode) {
            AnimationPlayMode.Once -> if (raw > sourceDuration + TIME_EPSILON) null else raw.coerceIn(0f, sourceDuration)
            AnimationPlayMode.ClampForever -> raw.coerceIn(0f, sourceDuration)

            AnimationPlayMode.Loop -> {
                if (raw > 0f && offset >= length - TIME_EPSILON && (raw % sourceDuration) in -TIME_EPSILON..TIME_EPSILON) {
                    sourceDuration
                } else {
                    raw.modPositive(sourceDuration)
                }
            }

            AnimationPlayMode.PingPong -> {
                val period = sourceDuration * 2f
                val phase = raw.modPositive(period)
                if (phase <= sourceDuration) phase else period - phase
            }
        }
    }

    /**
     * Clip weight at [time] from [weight] (or [weightCurve]) and smooth [fadeIn] / [fadeOut] ramps,
     * before same-row neighbor crossfade is applied.
     */
    fun weightAt(time: Float): Float {
        if (length <= DURATION_EPSILON || time < start - TIME_EPSILON || time > end + TIME_EPSILON) return 0f
        val local = (time - start).coerceIn(0f, length)
        val base = if (weightCurve.isNotEmpty()) {
            AnimCurve(weightCurve).valueAt(local, weight).coerceIn(0f, 1f)
        } else {
            weight.coerceIn(0f, 1f)
        }
        if (base <= 0f) return 0f
        val inFactor = if (fadeIn > DURATION_EPSILON) Easing.smoothStep(0f, min(fadeIn, length), local) else 1f
        val remaining = (length - local).coerceAtLeast(0f)
        val outFactor =
            if (fadeOut > DURATION_EPSILON) Easing.smoothStep(0f, min(fadeOut, length), remaining) else 1f
        return (base * inFactor * outFactor).coerceIn(0f, 1f)
    }

    companion object {
        const val MIN_SPEED = 0.05f
        const val MAX_SPEED = 20f
        internal const val DURATION_EPSILON = 1e-5f
        internal const val TIME_EPSILON = 1e-5f
    }
}

/** One active [AnimationClipPlacement] on a row with its resolved effective weight at a given instant. */
data class EvaluatedClipPlacement(
    val placement: AnimationClipPlacement,
    val weight: Float,
)

/**
 * Stateless NLA evaluation for [AnimationAsset.clips]: same-row auto-crossfade, multi-row pose layering,
 * subtree scoping, recursive `.anim` scene moment collection, and cycle protection.
 */
object AnimationNla {
    internal const val MAX_NESTING_DEPTH = 8
    private const val OVERLAP_EPSILON = 1e-4f
    private const val WEIGHT_EPSILON = 1e-5f

    /**
     * Evaluates active clips on a single row at [time], applying automatic S-curve crossfades wherever
     * two clips on the row overlap in time, and yielding cleanly at exact butt-splice boundaries (`A.end == B.start`).
     */
    fun evaluateRow(rowClips: List<AnimationClipPlacement>, time: Float): List<EvaluatedClipPlacement> {
        if (rowClips.isEmpty()) return emptyList()
        val ordered = rowClips.filterTo(ArrayList()) { clip ->
            clip.length > AnimationClipPlacement.DURATION_EPSILON &&
                !(time < clip.start - AnimationClipPlacement.TIME_EPSILON || time > clip.end + AnimationClipPlacement.TIME_EPSILON)
        }
        if (ordered.isEmpty()) return emptyList()
        if (ordered.size == 1) {
            val clip = ordered.single()
            val weight = clip.weightAt(time)
            return if (weight > WEIGHT_EPSILON) listOf(EvaluatedClipPlacement(clip, weight)) else emptyList()
        }
        ordered.sortWith(compareBy<AnimationClipPlacement> { it.start }.thenBy { it.end })

        val weights = FloatArray(ordered.size)
        for (i in ordered.indices) {
            val clip = ordered[i]
            // At an exact butt-splice (A.end == B.start), yield cleanly to B so the boundary frame is not double-counted.
            var buttSplicedNext = false
            if (time >= clip.end - AnimationClipPlacement.TIME_EPSILON) {
                for (j in i + 1..ordered.lastIndex) {
                    val next = ordered[j]
                    if (next.start > clip.end + AnimationClipPlacement.TIME_EPSILON) break
                    if (next.start <= clip.end + AnimationClipPlacement.TIME_EPSILON &&
                        next.start >= clip.end - OVERLAP_EPSILON &&
                        time >= next.start - AnimationClipPlacement.TIME_EPSILON &&
                        next.end > clip.end + OVERLAP_EPSILON
                    ) {
                        buttSplicedNext = true
                        break
                    }
                }
            }
            if (buttSplicedNext) continue
            weights[i] = clip.weightAt(time)
        }

        // Apply automatic S-curve crossfade across overlapping pairs on the same row.
        for (i in 0 until ordered.lastIndex) {
            val earlier = ordered[i]
            if (weights[i] <= WEIGHT_EPSILON) continue
            for (j in i + 1..ordered.lastIndex) {
                val later = ordered[j]
                if (later.start >= earlier.end - OVERLAP_EPSILON) break
                val overlapStart = later.start
                val overlapEnd = min(earlier.end, later.end)
                val span = overlapEnd - overlapStart
                if (span <= OVERLAP_EPSILON) continue
                if (time >= overlapStart - AnimationClipPlacement.TIME_EPSILON && time <= overlapEnd + AnimationClipPlacement.TIME_EPSILON) {
                    val alpha = Easing.smoothStep(overlapStart, overlapEnd, time)
                    weights[i] *= (1f - alpha)
                    weights[j] *= alpha
                }
            }
        }

        val result = ArrayList<EvaluatedClipPlacement>(ordered.size)
        for (i in ordered.indices) {
            val w = weights[i]
            if (w > WEIGHT_EPSILON) result += EvaluatedClipPlacement(ordered[i], w)
        }
        return result
    }

    fun sampleAssetInto(
        asset: AnimationAsset,
        out: AnimationPose,
        target: PoseTarget,
        time: Float,
        allowedNodes: Set<Int>?,
        context: BedrockContext,
        client: Boolean = true,
        visited: MutableSet<AnimationAsset>? = null,
        depth: Int = 0,
        includeChannels: Boolean = true,
        evaluation: AnimatorEvaluationContext? = null, elapsed: Float = time, weight: Float = 1f,
    ) {
        if (depth >= MAX_NESTING_DEPTH) return
        val guard = visited ?: Collections.newSetFromMap(IdentityHashMap<AnimationAsset, Boolean>())
        if (!guard.add(asset)) return
        try {
            val rootClips = ArrayList<AnimationClipPlacement>()
            val nestedClips = LinkedHashMap<ScenePoseModel, MutableList<AnimationClipPlacement>>()
            for (placement in asset.clips) {
                if (placement.target?.isExternal == true) continue
                val nested = resolveClipNestedModel(target.root, placement)
                if (nested != null) {
                    nestedClips.getOrPut(nested) { ArrayList() } += placement
                } else {
                    rootClips += placement
                }
            }

            val rootTracks = ArrayList<NodeAnimationTrack>()
            val nestedTracks = LinkedHashMap<ScenePoseModel, MutableList<Pair<SceneObject, NodeAnimationTrack>>>()
            val tracks = if (includeChannels) asset.channelView(time, client, target, depth, evaluation, elapsed, weight).nodes else emptyList()
            for (track in tracks) {
                if (track.target?.isExternal == true || track.target?.isScene == true) continue
                val nestedTarget = resolveTrackNestedModel(target.root, track)
                if (nestedTarget != null) {
                    nestedTracks.getOrPut(nestedTarget.first) { ArrayList() } += nestedTarget.second to track
                } else {
                    rootTracks += track
                }
            }

            if (rootClips.isNotEmpty()) {
                sampleClipRowsInto(
                    clips = rootClips,
                    acc = out,
                    target = target,
                    time = time,
                    allowedNodes = allowedNodes,
                    context = context,
                    client = client,
                    visited = guard,
                    depth = depth,
                    resolveRelativePaths = true,
                    evaluation = evaluation, parentWeight = weight,
                )
            }
            if (rootTracks.isNotEmpty()) {
                sampleDirectTracksInto(rootTracks, out, target, time, allowedNodes)
            }

            val allNestedModels = LinkedHashSet<ScenePoseModel>(nestedClips.size + nestedTracks.size)
            allNestedModels.addAll(nestedClips.keys)
            allNestedModels.addAll(nestedTracks.keys)

            for (nestedModel in allNestedModels) {
                val subTarget = nestedModel.prepareInstance()?.poseTarget() ?: continue
                val subPose = out.nestedPose(nestedModel)

                nestedClips[nestedModel]?.let { modelClips ->
                    sampleClipRowsInto(
                        clips = modelClips,
                        acc = subPose,
                        target = subTarget,
                        time = time,
                        allowedNodes = null,
                        context = context,
                        client = client,
                        visited = guard,
                        depth = depth,
                        resolveRelativePaths = false,
                        evaluation = evaluation, parentWeight = weight,
                    )
                }

                nestedTracks[nestedModel]?.let { modelTracks ->
                    for ((resolvedNode, track) in modelTracks) {
                        val nodeIndex = subTarget.nodeIndex(resolvedNode) ?: continue
                        sampleSingleNodeTrackInto(track, nodeIndex, subPose, subTarget, time)
                    }
                }
            }
        } finally {
            guard.remove(asset)
        }
    }

    private fun sampleClipRowsInto(
        clips: List<AnimationClipPlacement>,
        acc: AnimationPose,
        target: PoseTarget,
        time: Float,
        allowedNodes: Set<Int>?,
        context: BedrockContext,
        client: Boolean,
        visited: MutableSet<AnimationAsset>,
        depth: Int,
        resolveRelativePaths: Boolean,
        evaluation: AnimatorEvaluationContext?, parentWeight: Float,
    ) {
        val byRow = clips.groupBy { it.row }.toSortedMap()
        for ((_, rowClips) in byRow) {
            val active = evaluateRow(rowClips, time)
            if (active.isEmpty()) continue
            applyRowToPose(
                acc = acc,
                active = active,
                target = target,
                time = time,
                allowedNodes = allowedNodes,
                context = context,
                client = client,
                visited = visited,
                depth = depth,
                resolveRelativePaths = resolveRelativePaths,
                evaluation = evaluation, parentWeight = parentWeight,
            )
        }
    }

    private fun resolveNonRootNode(root: SceneObject?, addressed: AnimationTarget): SceneObject? {
        if (root == null || root.isRemoved || root.scene.isClosed) return null
        val node = addressed.resolveTargetNode(root) ?: return null
        return node.takeUnless { it === root || it.isRemoved }
    }

    private fun resolveClipNestedModel(root: SceneObject?, placement: AnimationClipPlacement): ScenePoseModel? {
        val subRoot = resolveNonRootNode(root, placement) ?: return null
        return subRoot.scene.poseEngineOrNull?.modelOf(subRoot)
    }

    /**
     * If [track] targets a bone/node strictly inside a nested mounted [ScenePoseModel] (not the nested model root
     * itself, whose own transform belongs to the parent [PoseTarget]), returns `(nestedModel, resolvedNode)`.
     */
    private fun resolveTrackNestedModel(
        root: SceneObject?,
        track: NodeAnimationTrack,
    ): Pair<ScenePoseModel, SceneObject>? {
        val resolvedNode = resolveNonRootNode(root, track) ?: return null
        val engine = root?.scene?.poseEngineOrNull ?: return null
        var cursor = resolvedNode.physicalParent
        while (cursor != null && cursor !== root) {
            engine.modelOf(cursor)?.let { return it to resolvedNode }
            cursor = cursor.physicalParent
        }
        return null
    }

    /**
     * Appends active [AnimationMoment]s for [asset] and any nested `.anim` clips in [AnimationAsset.clips]
     * at [time] (scaled by [weight]), ordered from lowest nested layer up to [asset] itself.
     */
    fun collectMoments(
        asset: AnimationAsset,
        time: Float,
        weight: Float,
        target: PoseTarget?,
        client: Boolean,
        out: MutableList<AnimationMoment>,
        scopePath: List<String> = emptyList(),
        evaluation: AnimatorEvaluationContext? = null, elapsed: Float = time,
    ) {
        if (weight <= WEIGHT_EPSILON) return
        val visited = Collections.newSetFromMap(IdentityHashMap<AnimationAsset, Boolean>())
        collectMomentsRecursive(asset, time, weight, target, client, out, scopePath, visited, depth = 0, evaluation = evaluation, elapsed = elapsed)
    }

    private fun collectMomentsRecursive(
        asset: AnimationAsset,
        time: Float,
        weight: Float,
        target: PoseTarget?,
        client: Boolean,
        out: MutableList<AnimationMoment>,
        scopePath: List<String>,
        visited: MutableSet<AnimationAsset>,
        depth: Int,
        contributions: List<ClipContribution> = emptyList(),
        additive: Boolean = false,
        includeChannels: Boolean = true,
        evaluation: AnimatorEvaluationContext?, elapsed: Float,
    ) {
        if (weight <= WEIGHT_EPSILON || depth > MAX_NESTING_DEPTH || !visited.add(asset)) return
        try {
            if (asset.clips.isNotEmpty() && depth < MAX_NESTING_DEPTH) {
                val byRow = asset.clips.groupBy { it.row }.toSortedMap()
                for ((_, rowClips) in byRow) {
                    for ((placement, clipWeight) in evaluateRow(rowClips, time)) {
                        val combinedWeight = weight * clipWeight
                        if (combinedWeight <= WEIGHT_EPSILON) continue
                        val address = placement.target
                        if (address?.isExternal == true || address?.isScene == true) continue
                        val placementPath = when {
                            address == null -> emptyList()
                            address.relative -> address.path
                            else -> {
                                val base = target?.root ?: continue
                                val node = base.scene.resolve(address) ?: continue
                                base.selfAddressOf(node)?.path ?: continue
                            }
                        }
                        val clipTarget = if (placementPath.isEmpty() || target == null) target else {
                            val node = target.root?.resolveRelative(placementPath) ?: continue
                            target.scopedTo(node)
                        }
                        val resolvedClip = placement.resolveClip(clipTarget, client) ?: continue
                        val nestedAsset = resolvedClip.asset ?: continue
                        if (placement.overridesChannels && nestedAsset.clips.isEmpty() && nestedAsset.attachments.isEmpty()) continue
                        val localTime = placement.localTimeAt(time, resolvedClip.duration) ?: continue
                        val childScope = scopePath + placementPath
                        val contribution = ClipContribution(rowClips, placement.start, rowClips.indexOfFirst { it === placement })
                        collectMomentsRecursive(
                            nestedAsset, localTime, combinedWeight, clipTarget, client, out, childScope, visited,
                            depth + 1, contributions + contribution, additive || placement.blendMode == LayerBlendMode.Additive,
                            includeChannels = !placement.overridesChannels,
                            evaluation = evaluation, elapsed = placement.elapsedAt(time),
                        )
                    }
                }
            }
            if (!includeChannels && asset.attachments.isEmpty()) return
            val frame = if (includeChannels) asset.channelView(time, client, target, depth, evaluation, elapsed, weight)
                else asset.copy(nodes = emptyList(), properties = emptyList())
            out += AnimationMoment(frame, time, weight, scopePath).also {
                it.contributions = contributions
                it.additive = additive
            }
        } finally {
            visited.remove(asset)
        }
    }

    private class SampledRowClip(
        val placement: AnimationClipPlacement,
        val pose: AnimationPose,
        val weight: Float,
    )

    private fun applyRowToPose(
        acc: AnimationPose,
        active: List<EvaluatedClipPlacement>,
        target: PoseTarget,
        time: Float,
        allowedNodes: Set<Int>?,
        context: BedrockContext,
        client: Boolean,
        visited: MutableSet<AnimationAsset>,
        depth: Int,
        resolveRelativePaths: Boolean,
        evaluation: AnimatorEvaluationContext?, parentWeight: Float,
    ) {
        val sampled = ArrayList<SampledRowClip>(active.size)
        for ((placement, weight) in active) {
            val clipTarget = if (resolveRelativePaths) resolvePlacementTarget(target, placement) ?: continue else target
            val resolved = placement.resolveClip(clipTarget, client) ?: continue
            if (placement.overridesChannels && resolved.asset?.clips?.isEmpty() == true) continue
            val localTime = placement.localTimeAt(time, resolved.duration) ?: continue
            val maskSet = clipTarget.mask(placement.mask)
            val effectiveAllowed = if (allowedNodes != null) maskSet.intersect(allowedNodes) else maskSet
            if (effectiveAllowed.isEmpty() && clipTarget.poseNodesByIndex.isNotEmpty()) continue

            val pose = sampleClipWithGuard(
                resolved, clipTarget, localTime, effectiveAllowed, context, client, visited, depth + 1, !placement.overridesChannels,
                evaluation, placement.elapsedAt(time), parentWeight * weight,
            )
            if (!pose.isEmpty) {
                sampled += SampledRowClip(placement, pose, weight)
            }
        }
        if (sampled.isEmpty()) return

        if (sampled.size == 1) {
            val single = sampled[0]
            mergePoseInto(acc, single.pose, single.placement.blendMode, single.weight)
            return
        }

        val touchedBones = LinkedHashSet<Int>()
        for (item in sampled) {
            for (entry in item.pose.entries) touchedBones += entry.key
        }

        val dominantMode = sampled.last().placement.blendMode
        val combinedPose = AnimationPose()
        for (nodeIndex in touchedBones) {
            var totalWeight = 0f
            for (item in sampled) {
                if (item.pose[nodeIndex] != null) totalWeight += item.weight
            }
            if (totalWeight <= WEIGHT_EPSILON) continue
            val mergedBone = combinedPose.bone(nodeIndex)
            mergedBone.cover = totalWeight.coerceIn(0f, 1f)
            mergedBone.translation = blendWeightedVec3(sampled, nodeIndex) { it.translation }
            mergedBone.rotation = blendWeightedQuat(sampled, nodeIndex)
            mergedBone.scale = blendWeightedVec3(sampled, nodeIndex) { it.scale }
            if (sampled.any { it.pose[nodeIndex]?.scaleOffset != null }) {
                mergedBone.scaleOffset = blendWeightedVec3(sampled, nodeIndex) {
                    if (it.scale != null) it.scaleOffset ?: Vec3f.ZERO else null
                }
            }
            mergedBone.weights = blendWeightedMorphs(sampled, nodeIndex)
        }
        mergePoseInto(acc, combinedPose, dominantMode, 1f)
    }

    private inline fun blendWeightedVec3(
        sampled: List<SampledRowClip>,
        nodeIndex: Int,
        selector: (BonePose) -> Vec3f?,
    ): Vec3f? {
        var sum = 0f
        for (item in sampled) {
            if (item.pose[nodeIndex]?.let(selector) != null) sum += item.weight
        }
        if (sum <= WEIGHT_EPSILON) return null
        val acc = MutableVec3f()
        for (item in sampled) {
            val vec = item.pose[nodeIndex]?.let(selector) ?: continue
            acc += vec * (item.weight / sum)
        }
        return acc
    }

    private fun blendWeightedQuat(sampled: List<SampledRowClip>, nodeIndex: Int): QuatF? {
        var sum = 0f
        for (item in sampled) {
            if (item.pose[nodeIndex]?.rotation != null) sum += item.weight
        }
        if (sum <= WEIGHT_EPSILON) return null
        val acc = MutableQuatF(0f, 0f, 0f, 0f)
        for (item in sampled) {
            val rot = item.pose[nodeIndex]?.rotation ?: continue
            val factor = item.weight / sum
            acc += rot * if (acc.dot(rot) < 0f) -factor else factor
        }
        return acc.norm()
    }

    private fun blendWeightedMorphs(sampled: List<SampledRowClip>, nodeIndex: Int): FloatArray? {
        var sum = 0f
        var maxSize = 0
        for (item in sampled) {
            val weights = item.pose[nodeIndex]?.weights ?: continue
            sum += item.weight
            if (weights.size > maxSize) maxSize = weights.size
        }
        if (sum <= WEIGHT_EPSILON || maxSize == 0) return null
        val acc = FloatArray(maxSize)
        for (item in sampled) {
            val weights = item.pose[nodeIndex]?.weights ?: continue
            val factor = item.weight / sum
            for (ch in weights.indices) acc[ch] += weights[ch] * factor
        }
        return acc
    }

    private fun sampleClipWithGuard(
        clip: AnimationClip,
        target: PoseTarget,
        localTime: Float,
        allowedNodes: Set<Int>,
        context: BedrockContext,
        client: Boolean,
        visited: MutableSet<AnimationAsset>,
        depth: Int,
        includeChannels: Boolean,
        evaluation: AnimatorEvaluationContext?, elapsed: Float, weight: Float,
    ): AnimationPose {
        val authored = clip.asset ?: return clip.samplePose(target, localTime, allowedNodes, context)
        if (authored in visited || depth > MAX_NESTING_DEPTH) return AnimationPose()
        val pose = AnimationPose()
        sampleAssetInto(authored, pose, target, localTime, allowedNodes, context, client, visited, depth, includeChannels, evaluation, elapsed, weight)
        return pose
    }

    private fun sampleDirectTracksInto(
        tracks: List<NodeAnimationTrack>,
        pose: AnimationPose,
        target: PoseTarget,
        time: Float,
        allowedNodes: Set<Int>?,
    ) {
        for (track in tracks) {
            val nodeIndex =
                resolveNodeIndex(target, track)?.takeIf { allowedNodes == null || it in allowedNodes } ?: continue
            sampleSingleNodeTrackInto(track, nodeIndex, pose, target, time)
        }
    }

    private fun sampleSingleNodeTrackInto(
        track: NodeAnimationTrack,
        nodeIndex: Int,
        pose: AnimationPose,
        target: PoseTarget,
        time: Float,
    ) {
        when (track.property) {
            NodeTrackProperty.POSITION -> {
                val bone = pose[nodeIndex] ?: pose.bone(nodeIndex).also { it.cover = 1f }
                val rest =
                    if (track.absoluteOrigin) target.poseNodesByIndex[bone.node]?.let(target::restTransformOf) else null
                val value = if (rest != null) {
                    sampleAbsoluteVec3(track, time, rest.translation) - rest.translation
                } else {
                    track.valueAt(time)
                }
                bone.translation = (bone.translation ?: Vec3f.ZERO) + value
            }

            NodeTrackProperty.ROTATION -> {
                val bone = pose[nodeIndex] ?: pose.bone(nodeIndex).also { it.cover = 1f }
                val rest =
                    if (track.absoluteOrigin) target.poseNodesByIndex[bone.node]?.let(target::restTransformOf) else null
                val rotation = if (rest != null) {
                    val absEuler = sampleAbsoluteVec3(track, time, rest.rotation.eulerDegreesXyz())
                    rest.rotation.conjugate() * eulerRotationXyz(absEuler)
                } else {
                    track.rotationAt(time)
                }
                bone.rotation = MutableQuatF(bone.rotation ?: QuatF.IDENTITY).mul(rotation).norm()
            }

            NodeTrackProperty.SCALE -> {
                val bone = pose[nodeIndex] ?: pose.bone(nodeIndex).also { it.cover = 1f }
                val rest =
                    if (track.absoluteOrigin) target.poseNodesByIndex[bone.node]?.let(target::restTransformOf) else null
                val scale = if (rest != null) {
                    val absScale = sampleAbsoluteVec3(track, time, rest.scale)
                    val base = rest.scale
                    fun singular(axis: Float) = axis in -1e-6f..1e-6f
                    if (singular(base.x) || singular(base.y) || singular(base.z)) {
                        bone.scaleOffset = Vec3f(
                            if (singular(base.x)) absScale.x - base.x else 0f,
                            if (singular(base.y)) absScale.y - base.y else 0f,
                            if (singular(base.z)) absScale.z - base.z else 0f,
                        )
                    }
                    Vec3f(
                        if (singular(base.x)) 1f else absScale.x / base.x,
                        if (singular(base.y)) 1f else absScale.y / base.y,
                        if (singular(base.z)) 1f else absScale.z / base.z,
                    )
                } else {
                    track.valueAt(time)
                }
                bone.scale = (bone.scale ?: Vec3f.ONES) * scale
            }

            NodeTrackProperty.WEIGHTS -> {
                val bone = pose[nodeIndex] ?: pose.bone(nodeIndex).also { it.cover = 1f }
                val weights = track.weightsAt(time)
                if (weights.isNotEmpty()) bone.weights = weights
            }

            NodeTrackProperty.ENABLED -> Unit
        }
    }

    /**
     * Merges [incoming] into [acc] using [blendMode] and [weight] in rest-relative delta space,
     * leaving bones and channels absent from [incoming] untouched in [acc].
     */
    fun mergePoseInto(
        acc: AnimationPose,
        incoming: AnimationPose,
        blendMode: LayerBlendMode,
        weight: Float,
    ) {
        val clamped = weight.coerceIn(0f, 1f)
        if (incoming.isEmpty || clamped <= WEIGHT_EPSILON) return

        for ((nodeIndex, src) in incoming.entries) {
            val w = (clamped * src.cover.coerceIn(0f, 1f)).coerceIn(0f, 1f)
            if (w <= WEIGHT_EPSILON) continue
            val dst = acc.bone(nodeIndex)

            when (blendMode) {
                LayerBlendMode.Override -> {
                    src.translation?.let { sampled ->
                        val prev = dst.translation ?: Vec3f.ZERO
                        dst.translation = Vec3f(prev).mix(sampled, w)
                    }
                    src.rotation?.let { sampled ->
                        val prev = dst.rotation ?: QuatF.IDENTITY
                        dst.rotation = QuatF(prev).mix(sampled, w)
                    }
                    src.scale?.let { sampled ->
                        val prev = dst.scale ?: Vec3f.ONES
                        dst.scale = Vec3f(prev).mix(sampled, w)
                        if (dst.scaleOffset != null || src.scaleOffset != null) {
                            dst.scaleOffset = (dst.scaleOffset ?: Vec3f.ZERO).mix(src.scaleOffset ?: Vec3f.ZERO, w)
                        }
                    }
                    src.weights?.let { sampled ->
                        val prev = dst.weights
                        val size = maxOf(prev?.size ?: 0, sampled.size)
                        dst.weights = FloatArray(size) { i ->
                            val a = prev?.getOrNull(i) ?: 0f
                            val b = sampled.getOrElse(i) { a }
                            a + (b - a) * w
                        }
                    }
                }

                LayerBlendMode.Additive -> {
                    src.translation?.let { sampled ->
                        val prev = dst.translation ?: Vec3f.ZERO
                        dst.translation = prev + sampled * w
                    }
                    src.rotation?.let { sampled ->
                        val prev = dst.rotation ?: QuatF.IDENTITY
                        val delta = QuatF.IDENTITY.mix(sampled, w)
                        dst.rotation = MutableQuatF(prev).mul(delta).norm()
                    }
                    src.scale?.let { sampled ->
                        val prev = dst.scale ?: Vec3f.ONES
                        val delta = Vec3f.ONES.mix(sampled, w)
                        dst.scale = prev * delta
                        if (dst.scaleOffset != null || src.scaleOffset != null) {
                            dst.scaleOffset = (dst.scaleOffset ?: Vec3f.ZERO) * delta + (src.scaleOffset ?: Vec3f.ZERO) * w
                        }
                    }
                    src.weights?.let { sampled ->
                        val prev = dst.weights
                        val size = maxOf(prev?.size ?: 0, sampled.size)
                        dst.weights = FloatArray(size) { i ->
                            (prev?.getOrNull(i) ?: 0f) + sampled.getOrElse(i) { 0f } * w
                        }
                    }
                }
            }
        }

        if (incoming.nestedPoses.isNotEmpty()) {
            for ((model, nestedIncoming) in incoming.nestedPoses) {
                mergePoseInto(acc.nestedPose(model), nestedIncoming, blendMode, clamped)
            }
        }
    }

    private fun resolvePlacementTarget(target: PoseTarget, placement: AnimationClipPlacement): PoseTarget? {
        val address = placement.target ?: return target
        if (address.isSelfRoot) return target
        val subRoot = target.node(address) ?: return null
        return target.scopedTo(subRoot)
    }

    private fun resolveNodeIndex(target: PoseTarget, track: NodeAnimationTrack): Int? {
        track.target?.let { return target.nodeIndex(it) }
        if (track.node.isNotBlank()) return target.nodeIndex(track.node)
        return target.root?.let(target::nodeIndex)
    }

    internal fun sampleAbsoluteVec3(track: NodeAnimationTrack, time: Float, fallback: Vec3f): Vec3f {
        var x = fallback.x
        var y = fallback.y
        var z = fallback.z
        for (curve in track.curves) {
            if (!curve.visible || curve.keys.isEmpty()) continue
            val sampled = AnimCurve(curve.keys).valueAt(time)
            fun axis(rest: Float) = if (curve.influence >= 1f) sampled else rest + (sampled - rest) * curve.influence
            when (curve.channel) {
                0 -> x = axis(x)
                1 -> y = axis(y)
                2 -> z = axis(z)
            }
        }
        return Vec3f(x, y, z)
    }
}

private fun Float.modPositive(divisor: Float): Float = (this % divisor + divisor) % divisor
