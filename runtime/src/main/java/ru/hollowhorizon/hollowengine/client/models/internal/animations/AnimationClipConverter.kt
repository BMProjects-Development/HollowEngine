package ru.hollowhorizon.hollowengine.client.models.internal.animations

import ru.hollowhorizon.hollowengine.client.models.bedrock.BedrockContext
import ru.hollowhorizon.hollowengine.client.models.bedrock.BedrockInterpolator
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.animations.interpolations.Interpolator
import ru.hollowhorizon.hollowengine.client.models.internal.animations.interpolations.StaticInterpolator
import ru.hollowhorizon.hollowengine.client.models.internal.animations.interpolations.SteppedInterpolator
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.eulerDegreesXyz
import kotlin.math.ceil
import kotlin.math.max

/**
 * Converts any runtime [AnimationClip] (from `.gltf`, `.glb`, `.fbx`, `.bbmodel`, or `.animation.json`)
 * into an editable/inspectable [AnimationAsset] with [NodeAnimationTrack] curves.
 *
 * Used both for read-only inspection of virtual model sub-files in the IDE and for selective
 * track import/replacement in the `.anim` editor.
 */
object AnimationClipConverter {
    private const val FALLBACK_SAMPLE_FPS = 30f

    /**
     * Converts [clip] into an [AnimationAsset]. If [clip] is already an [AuthoredAnimationClip],
     * returns its underlying [AnimationAsset] directly.
     */
    fun toAnimationAsset(
        clip: AnimationClip,
        model: Model? = null,
        previewTarget: String = "",
        properties: Set<NodeTrackProperty> = DEFAULT_PROPERTIES,
        nodeNames: Map<Int, String> = emptyMap(),
    ): AnimationAsset {
        clip.asset?.let { existing ->
            val filteredNodes = existing.nodes.filter { it.property in properties }
            return existing.copy(
                previewTarget = previewTarget.ifBlank { existing.previewTarget },
                nodes = filteredNodes,
            )
        }
        val nodesByIndex = model?.let(::indexNodes).orEmpty()
        val tracks = ArrayList<NodeAnimationTrack>()
        for ((nodeIndex, data) in clip.nodes) {
            val def = nodesByIndex[nodeIndex]
            val nodeName = nodeNames[nodeIndex]?.takeIf { it.isNotBlank() } ?: def?.name?.takeIf { it.isNotBlank() }
            ?: "node_$nodeIndex"

            if (NodeTrackProperty.POSITION in properties) {
                data.translation?.let { interp ->
                    val curves = extractVec3Curves(interp, clip.duration)
                    if (curves.isNotEmpty()) {
                        tracks += NodeAnimationTrack(
                            node = nodeName,
                            property = NodeTrackProperty.POSITION,
                            curves = curves
                        )
                    }
                }
            }
            if (NodeTrackProperty.ROTATION in properties) {
                data.rotation?.let { interp ->
                    val sampleQuat: (Float, BedrockContext) -> QuatF = if (clip.poseTransform != null) {
                        { t, ctx ->
                            clip.samplePose(null, t, allowedNodes = null, context = ctx)[nodeIndex]?.rotation
                                ?: QuatF.IDENTITY
                        }
                    } else {
                        { t, ctx -> interp.compute(t, ctx) }
                    }
                    val curves = extractQuatEulerCurves(interp, clip.duration, sampleQuat)
                    if (curves.isNotEmpty()) {
                        tracks += NodeAnimationTrack(
                            node = nodeName,
                            property = NodeTrackProperty.ROTATION,
                            curves = curves
                        )
                    }
                }
            }
            if (NodeTrackProperty.SCALE in properties) {
                data.scale?.let { interp ->
                    val curves = extractVec3Curves(interp, clip.duration)
                    if (curves.isNotEmpty()) {
                        tracks += NodeAnimationTrack(
                            node = nodeName,
                            property = NodeTrackProperty.SCALE,
                            curves = curves
                        )
                    }
                }
            }
            if (NodeTrackProperty.WEIGHTS in properties) {
                data.weights?.let { interp ->
                    val curves = extractWeightsCurves(interp, clip.duration)
                    if (curves.isNotEmpty()) {
                        tracks += NodeAnimationTrack(
                            node = nodeName,
                            property = NodeTrackProperty.WEIGHTS,
                            curves = curves
                        )
                    }
                }
            }
        }
        return AnimationAsset(
            previewTarget = previewTarget,
            duration = max(clip.duration, 0.1f),
            nodes = tracks,
        )
    }

    private fun indexNodes(model: Model): Map<Int, NodeDefinition> {
        val map = LinkedHashMap<Int, NodeDefinition>()
        fun visit(def: NodeDefinition) {
            map[def.index] = def
            def.children.forEach(::visit)
        }
        model.scenes.forEach { scene -> scene.nodes.forEach(::visit) }
        return map
    }

    private fun extractVec3Curves(
        interp: Interpolator<Vec3f>,
        duration: Float,
    ): List<TrackCurve> {
        val (times, mode) = sampleTimesAndMode(interp, duration)
        if (times.isEmpty()) return emptyList()
        val xs = ArrayList<CurveKey>(times.size)
        val ys = ArrayList<CurveKey>(times.size)
        val zs = ArrayList<CurveKey>(times.size)
        val ctx = BedrockContext.EMPTY
        for (i in times.indices) {
            val t = times[i]
            val v = interp.compute(t, ctx)
            val keyMode = mode(i)
            xs += CurveKey(t, v.x, keyMode)
            ys += CurveKey(t, v.y, keyMode)
            zs += CurveKey(t, v.z, keyMode)
        }
        return listOf(
            TrackCurve(0, keys = xs),
            TrackCurve(1, keys = ys),
            TrackCurve(2, keys = zs),
        )
    }

    private fun extractQuatEulerCurves(
        interp: Interpolator<QuatF>,
        duration: Float,
        sampleQuat: (Float, BedrockContext) -> QuatF,
    ): List<TrackCurve> {
        val (times, mode) = sampleTimesAndMode(interp, duration)
        if (times.isEmpty()) return emptyList()
        val xs = ArrayList<CurveKey>(times.size)
        val ys = ArrayList<CurveKey>(times.size)
        val zs = ArrayList<CurveKey>(times.size)
        val ctx = BedrockContext.EMPTY
        var prevX = 0f
        var prevY = 0f
        var prevZ = 0f
        for (i in times.indices) {
            val t = times[i]
            val euler = sampleQuat(t, ctx).eulerDegreesXyz()
            val primaryX = unwrapAngle(prevX, euler.x)
            val primaryY = unwrapAngle(prevY, euler.y)
            val primaryZ = unwrapAngle(prevZ, euler.z)
            val altX = unwrapAngle(prevX, euler.x + 180f)
            val altY = unwrapAngle(prevY, 180f - euler.y)
            val altZ = unwrapAngle(prevZ, euler.z + 180f)
            val primaryDist = distSq(prevX, prevY, prevZ, primaryX, primaryY, primaryZ)
            val altDist = distSq(prevX, prevY, prevZ, altX, altY, altZ)
            val (x, y, z) = if (altDist + 1e-3f < primaryDist) {
                Triple(altX, altY, altZ)
            } else {
                Triple(primaryX, primaryY, primaryZ)
            }
            prevX = x
            prevY = y
            prevZ = z
            val keyMode = mode(i)
            xs += CurveKey(t, x, keyMode)
            ys += CurveKey(t, y, keyMode)
            zs += CurveKey(t, z, keyMode)
        }
        return listOf(
            TrackCurve(0, keys = xs),
            TrackCurve(1, keys = ys),
            TrackCurve(2, keys = zs),
        )
    }

    private fun distSq(x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float): Float {
        val dx = x1 - x0
        val dy = y1 - y0
        val dz = z1 - z0
        return dx * dx + dy * dy + dz * dz
    }

    private fun unwrapAngle(previous: Float, next: Float): Float {
        var result = next
        while (result - previous > 180f) result -= 360f
        while (result - previous < -180f) result += 360f
        return result
    }

    private fun extractWeightsCurves(
        interp: Interpolator<FloatArray>,
        duration: Float,
    ): List<TrackCurve> {
        val (times, mode) = sampleTimesAndMode(interp, duration)
        if (times.isEmpty()) return emptyList()
        val ctx = BedrockContext.EMPTY
        val samples = times.map { interp.compute(it, ctx) }
        val channelCount = samples.maxOfOrNull { it.size } ?: 0
        if (channelCount == 0) return emptyList()
        return List(channelCount) { channel ->
            val keys = times.mapIndexed { i, t ->
                val value = samples[i].getOrElse(channel) { 0f }
                CurveKey(t, value, mode(i))
            }
            TrackCurve(channel, keys = keys)
        }
    }

    private fun <T> sampleTimesAndMode(
        interp: Interpolator<T>,
        duration: Float,
    ): Pair<FloatArray, (Int) -> CurveInterpolation> = when (interp) {
        is SteppedInterpolator<*> -> interp.keys to { CurveInterpolation.CONSTANT }
        is StaticInterpolator<*> -> interp.keys to { CurveInterpolation.LINEAR }
        is BedrockInterpolator<*> -> {
            val entries = interp.keys.entries.toList()
            val times = FloatArray(entries.size) { entries[it].key }
            times to { idx ->
                when (entries.getOrNull(idx)?.value?.smooth) {
                    "step" -> CurveInterpolation.CONSTANT
                    "catmullrom" -> CurveInterpolation.BEZIER
                    else -> CurveInterpolation.LINEAR
                }
            }
        }

        else -> {
            val len = max(duration, interp.duration)
            if (len <= 0f) {
                floatArrayOf(0f) to { CurveInterpolation.LINEAR }
            } else {
                val steps = max(1, ceil(len * FALLBACK_SAMPLE_FPS).toInt())
                FloatArray(steps + 1) { i -> (i.toFloat() / steps) * len } to { CurveInterpolation.LINEAR }
            }
        }
    }

    val DEFAULT_PROPERTIES: Set<NodeTrackProperty> = setOf(
        NodeTrackProperty.POSITION,
        NodeTrackProperty.ROTATION,
        NodeTrackProperty.SCALE,
        NodeTrackProperty.WEIGHTS,
    )
}
