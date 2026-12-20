package ru.hollowhorizon.hollowengine.client.models.internal.animator

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.bedrock.MolangDefaults
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AuthoredAnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.models.internal.v2.ClientMesh
import ru.hollowhorizon.hollowengine.client.models.internal.v2.resetMeshMorphWeights
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.animation.AnimationAssets
import ru.hollowhorizon.hollowengine.common.animation.AnimationNla
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngineOrNull
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.deg
import java.util.*
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorExpressionEvaluator as evaluator

class PoseTarget private constructor(
    val poseNodesByIndex: Map<Int, SceneObject>,
    val animations: Map<String, AnimationClip>,
    val molangDefaults: MolangDefaults,
    val root: SceneObject?,
    private val state: State,
) {
    constructor(
        poseNodesByIndex: Map<Int, SceneObject>,
        animations: Map<String, AnimationClip> = emptyMap(),
        molangDefaults: MolangDefaults = MolangDefaults.EMPTY,
        root: SceneObject? = null,
    ) : this(poseNodesByIndex, animations, molangDefaults, root, State())

    private class State {
        val animated = BitSet()
        val initial = IdentityHashMap<SceneObject, TrsTransformF>()
        val morphs = HashMap<Int, MorphState>()
    }

    init {
        require(poseNodesByIndex.all { (index, node) -> node.modelSource == null || index == node.poseIndex }) {
            "Model pose node indices must match their map keys"
        }
    }

    private class MorphState(val base: FloatArray, val current: FloatArray = base.copyOf())

    private val masks = HashMap<BoneMask, Set<Int>>()
    private val animatedNodes = state.animated
    private val initialPoses = state.initial
    private val fallbackMorphs = state.morphs
    private var sceneView: PoseTarget? = null

    /** Scene clips may address the model holder itself. Rig and physics indices remain bone-only. */
    internal fun includingRoot(): PoseTarget {
        val holder = root ?: return this
        if (nodeIndex(holder) != null) return this
        sceneView?.let { return it }
        val index = maxOf(-1, poseNodesByIndex.keys.maxOrNull() ?: -1) + 1
        return PoseTarget(poseNodesByIndex + (index to holder), animations, molangDefaults, holder, state)
            .also { sceneView = it }
    }

    private val animatedTarget get() = sceneView ?: this
    private val authoredClipCache = IdentityHashMap<AnimationAsset, AuthoredAnimationClip>()
    private val scopedTargets = IdentityHashMap<SceneObject, PoseTarget>()

    /**
     * Returns a view of this [PoseTarget] rooted at [subRoot], preserving the outer integer node indices
     * while scoping relative path and name lookups to [subRoot]'s subtree.
     */
    fun scopedTo(subRoot: SceneObject): PoseTarget {
        if (subRoot === root) return this
        if (!subRoot.isRemoved && !subRoot.scene.isClosed) {
            subRoot.scene.poseEngineOrNull?.modelOf(subRoot)?.prepareInstance()?.let { subInstance ->
                return subInstance.poseTarget()
            }
        }
        return scopedTargets.getOrPut(subRoot) {
            val subset = LinkedHashMap<Int, SceneObject>()
            for ((index, node) in poseNodesByIndex) {
                if (isInsideSubtree(node, subRoot)) subset[index] = node
            }
            PoseTarget(
                poseNodesByIndex = subset,
                animations = animations,
                molangDefaults = molangDefaults,
                root = subRoot,
            )
        }
    }

    private fun isInsideSubtree(node: SceneObject, ancestor: SceneObject): Boolean {
        var cursor: SceneObject? = node
        while (cursor != null) {
            if (cursor === ancestor) return true
            cursor = cursor.physicalParent
        }
        return false
    }

    fun isNodeAnimated(index: Int): Boolean = index >= 0 && animatedNodes.get(index)

    internal fun animatedRestPose(node: SceneObject): TrsTransformF? {
        val index = animatedTarget.nodeIndex(node) ?: return null
        return if (isNodeAnimated(index)) restTransformOf(node) else null
    }

    internal fun collectRestPoses(into: MutableMap<SceneObject, TrsTransformF>) {
        var index = animatedNodes.nextSetBit(0)
        while (index >= 0) {
            val node = animatedTarget.poseNodesByIndex[index]
            if (node != null && !node.isRemoved) into[node] = restTransformOf(node)
            index = animatedNodes.nextSetBit(index + 1)
        }
    }

    internal fun markNodeAnimated(index: Int) {
        if (index >= 0) animatedNodes.set(index)
    }

    fun acceptsPose(node: SceneObject): Boolean =
        if (node.modelSource != null) node.acceptsPose else isEnabledInHierarchy(node)

    private fun isEnabledInHierarchy(node: SceneObject): Boolean {
        if (node.isRemoved || node.scene.isClosed) return false
        var cursor: SceneObject? = node
        while (cursor != null) {
            if (!cursor.enabled || cursor.isRemoved) return false
            cursor = cursor.physicalParent
        }
        return true
    }

    internal fun forgetRestPose(node: SceneObject) {
        initialPoses.remove(node)
    }

    fun restTransformOf(node: SceneObject): TrsTransformF =
        node.modelRestPose() ?: initialPoses.getOrPut(node) { TrsTransformF().set(SceneConstraintSolver.unconstrainedPose(node)) }

    /** Resolves a clip by local model name, virtual `model#clip` reference, or authored `.anim` asset id. */
    fun resolveAnimation(id: String, client: Boolean = true): AnimationClip? {
        if (id.isBlank()) return null
        animations[id]?.let { return it }
        val hash = id.indexOf('#')
        val isHashReference =
            CompanionMeta.expandHashReference(id, AnimationAssets.SUFFIX) != null
        if (hash > 0 && client && !isHashReference) {
            val modelId = ResourceLocation.tryParse(id.substring(0, hash))
            val clipName = id.substring(hash + 1)
            if (modelId != null && clipName.isNotBlank()) {
                HollowModelManager.getOrCreate(modelId).value.animationsByName[clipName]?.let { return it }
            }
        }
        val asset = AnimationAssets.of(id, client) ?: return null
        return authoredClipCache.getOrPut(asset) { AuthoredAnimationClip(id, asset) }
    }

    fun morphWeights(nodeIndex: Int): FloatArray {
        val node = poseNodesByIndex[nodeIndex] ?: return EMPTY_MORPH_WEIGHTS
        for (value in node.components.values) {
            val surface = (value as? ClientMesh)?.surface() ?: continue
            return surface.morphWeights
        }
        return fallbackMorphState(nodeIndex, node)?.current ?: EMPTY_MORPH_WEIGHTS
    }

    internal fun applyMorphWeights(
        nodeIndex: Int,
        sampled: FloatArray,
        reference: FloatArray?,
        blendMode: LayerBlendMode,
        weight: Float,
    ) {
        val node = poseNodesByIndex[nodeIndex] ?: return
        var appliedToSurface = false
        for (value in node.components.values) {
            val surface = (value as? ClientMesh)?.surface() ?: continue
            blendWeights(
                current = surface.morphWeights,
                sampled = sampled,
                reference = reference ?: surface.baseMorphWeights,
                blendMode = blendMode,
                weight = weight,
            )
            appliedToSurface = true
        }
        if (!appliedToSurface) {
            val state = fallbackMorphState(nodeIndex, node) ?: return
            blendWeights(
                current = state.current,
                sampled = sampled,
                reference = reference ?: state.base,
                blendMode = blendMode,
                weight = weight,
            )
        }
    }

    internal var hierarchyChanged = false

    /** Hierarchy edits may renumber plain nodes while their transforms still contain the last sample. */
    internal fun inheritPose(previous: PoseTarget?) {
        if (previous == null || previous.root !== root || previous.animatedNodes.isEmpty) return
        val destination = if (previous.sceneView != null) includingRoot() else this
        for ((oldIndex, node) in previous.animatedTarget.poseNodesByIndex) {
            if (!previous.isNodeAnimated(oldIndex) || node.isRemoved) continue
            val index = destination.nodeIndex(node) ?: continue
            markNodeAnimated(index)
            previous.initialPoses[node]?.let { initialPoses[node] = it }
        }
    }

    private fun restore(index: Int, node: SceneObject) {
        if (index >= 0) animatedNodes.clear(index)
        SceneConstraintSolver.restore(node)
        val rest = initialPoses.remove(node) ?: node.modelRestPose()
        if (rest != null && !node.localTransform.hasSamePoseAs(rest)) node.localTransform.set(rest)
        if (node.modelSource == null) return
        node.resetMeshMorphWeights()
        fallbackMorphs[index]?.let { state ->
            if (state.current.isNotEmpty()) state.base.copyInto(state.current)
        }
    }

    /** Hidden branches normally freeze. A released actor must not keep a borrowed pose when shown again. */
    internal fun releaseFrozen(nodes: Set<SceneObject>) {
        var index = animatedNodes.nextSetBit(0)
        while (index >= 0) {
            val node = animatedTarget.poseNodesByIndex[index]
            if (node != null && node in nodes && !node.isRemoved && !acceptsPose(node)) restore(index, node)
            index = animatedNodes.nextSetBit(index + 1)
        }
    }

    fun resetPose() {
        for ((index, node) in animatedTarget.poseNodesByIndex) {
            if (acceptsPose(node)) restore(index, node)
        }
        val baseRoot = root
        if (baseRoot != null && !baseRoot.isRemoved && !baseRoot.scene.isClosed) {
            baseRoot.scene.poseEngineOrNull?.resetDescendantModels(baseRoot)
        }
    }

    private fun fallbackMorphState(nodeIndex: Int, node: SceneObject): MorphState? {
        fallbackMorphs[nodeIndex]?.let { return it }
        val base =
            (node.modelSource as? NodeDefinition)?.mesh?.primitives?.firstOrNull()?.weights?.takeIf { it.isNotEmpty() }
                ?: return null
        return MorphState(base).also { fallbackMorphs[nodeIndex] = it }
    }

    private val indicesByNode: Map<SceneObject, Int> by lazy {
        IdentityHashMap<SceneObject, Int>(poseNodesByIndex.size).apply {
            poseNodesByIndex.forEach { (index, node) -> put(node, index) }
        }
    }

    private val nodesByName: Map<String, Int> by lazy {
        buildMap {
            poseNodesByIndex.forEach { (index, node) ->
                if (node.modelSource != null) {
                    putIfAbsent(node.poseName, index)
                    putIfAbsent(node.source.path, index)
                } else {
                    putIfAbsent(node.name, index)
                }
            }
        }
    }

    fun nodeIndex(node: SceneObject): Int? = indicesByNode[node]

    fun nodeIndex(name: String): Int? = nodesByName[name]

    fun nodeIndex(path: List<String>): Int? {
        val resolved = if (path.isEmpty()) root else root?.resolveRelative(path)
        return resolved?.let(indicesByNode::get)
    }

    fun nodeIndex(address: SceneAddress): Int? {
        val resolved = if (!address.isScene && address.relative && !address.isExternal) {
            val base = root ?: return null
            if (address.path.isEmpty()) base else base.resolveRelative(address.path)
        } else {
            (root ?: poseNodesByIndex.values.firstOrNull())?.scene?.resolve(address)
        } ?: return null
        return indicesByNode[resolved]
    }

    fun node(name: String): SceneObject? = nodeIndex(name)?.let(poseNodesByIndex::get)

    fun node(address: SceneAddress): SceneObject? = nodeIndex(address)?.let(poseNodesByIndex::get)

    fun mask(mask: BoneMask): Set<Int> = masks.getOrPut(mask) {
        poseNodesByIndex.entries.asSequence().filter { (_, node) ->
            val name = if (node.modelSource != null) node.poseName else node.name
            val path = if (node.modelSource != null) node.source.path else node.name
            (mask.includes.isEmpty() || mask.includes.any { it == name || path.endsWith(it) }) &&
                    mask.excludes.none { it == name || path.endsWith(it) }
        }.map { it.key }.toSet()
    }

    fun apply(pose: AnimationPose, blendMode: LayerBlendMode, weight: Float, reference: AnimationPose? = null) {
        applyAnimationPose(pose, this, blendMode, weight, reference)
    }

    companion object {
        private val EMPTY_MORPH_WEIGHTS = FloatArray(0)

        /**
         * Builds a unified [PoseTarget] over any [SceneObject] subtree: imported model bones keep their
         * model pose indices, and regular [SceneObject] nodes receive deterministic indices in the same space.
         */
        fun forHierarchy(
            root: SceneObject,
            animations: Map<String, AnimationClip> = emptyMap(),
            molangDefaults: MolangDefaults = MolangDefaults.EMPTY,
            includeRoot: Boolean = true,
        ): PoseTarget {
            val byIndex = LinkedHashMap<Int, SceneObject>()
            val plainNodes = ArrayList<SceneObject>()
            var maxModelIndex = -1

            val engine = root.takeUnless { it.isRemoved || it.scene.isClosed }?.scene?.poseEngineOrNull
            fun visit(node: SceneObject) {
                if (node.isRemoved) return
                val isNestedModelRoot = node !== root && (node.hasMountedModel || engine?.modelOf(node) != null)
                if (node.modelSource != null) {
                    val idx = node.poseIndex
                    byIndex[idx] = node
                    if (idx > maxModelIndex) maxModelIndex = idx
                } else if ((includeRoot || node !== root) && !node.isSynthetic) {
                    plainNodes += node
                }
                if (isNestedModelRoot) return
                for (child in node.physicalChildren) visit(child)
            }
            visit(root)

            var nextIndex = maxModelIndex + 1
            for (node in plainNodes) {
                byIndex[nextIndex++] = node
            }
            return PoseTarget(
                poseNodesByIndex = byIndex,
                animations = animations,
                molangDefaults = molangDefaults,
                root = root,
            )
        }
    }
}

/** What a layer contributes: a pose, an extra weight factor, and what to blend it against. */
class LayerPose(
    val pose: AnimationPose,
    val weightScale: Float = 1f,
    val reference: AnimationPose? = null,
)

/**
 * One contributor to a hierarchy's pose.
 *
 * Layers are stacked by [priority] and blended in.
 */
interface AnimationLayer {
    val id: String
    val priority: Int get() = 0
    val blendMode: LayerBlendMode get() = LayerBlendMode.Override

    /** True once the layer has nothing left to do and can be dropped, as a finished one-shot clip. */
    val finished: Boolean get() = false

    /** How strongly the layer contributes; zero skips it entirely, [sample] is not even called. */
    fun weight(context: AnimatorEvaluationContext): Float = 1f

    /** Null when the layer has nothing to contribute this frame. */
    fun sample(target: PoseTarget, context: AnimatorEvaluationContext): LayerPose?
}

/**
 * A layer described by the animator component: it takes its priority, weight, fade-in and mask from the
 * spec, and leaves only the sampling to the subclass.
 */
abstract class SpecLayer(initialSpec: AnimatorLayerSpec) : AnimationLayer {
    var spec: AnimatorLayerSpec = initialSpec
        private set

    override val id: String get() = spec.id
    override val priority: Int get() = spec.priority
    override val blendMode: LayerBlendMode get() = spec.blendMode

    /** Seconds this layer has existed, which is what the fade-in is measured against. */
    var age: Float = 0f
        private set

    /** Where the layer is inside its animation, for callers showing progress. */
    open val time: Float get() = 0f

    /**
     * Applies a new description without discarding playback owned by this layer.
     */
    fun reconfigure(next: AnimatorLayerSpec): Boolean {
        if (next.id != id || !accepts(next)) return false
        spec = next
        onReconfigured(next)
        return true
    }

    override fun weight(context: AnimatorEvaluationContext): Float {
        age = nextAge(context)
        context.layerAge = age
        context.layerTime = time
        val declared = evaluator.float(spec.weight, context).coerceIn(0f, 1f)
        context.layerWeight = declared
        val fadeIn = if (spec.fadeIn <= 0f) 1f else (age / spec.fadeIn).coerceIn(0f, 1f)
        return declared * fadeIn
    }

    /** The layer's age this frame: by default it grows by the frame's step. */
    protected open fun nextAge(context: AnimatorEvaluationContext): Float = age + context.deltaTime.coerceAtLeast(0f)

    protected abstract fun accepts(spec: AnimatorLayerSpec): Boolean

    protected open fun onReconfigured(spec: AnimatorLayerSpec) = Unit

    protected fun mask(target: PoseTarget): Set<Int> = target.mask(spec.mask)
}

/**
 * Plays one clip (either a virtual model clip or an authored `.anim` asset).
 *
 * Supports game-time-anchored playback, sections, fade-out, and scene effects (`ComponentFields`/`attachments`).
 */
class ClipLayer(clip: ClipAnimationLayerSpec) : SpecLayer(clip) {
    private val playback = ClipPlayback()
    private val clip: ClipAnimationLayerSpec get() = spec as ClipAnimationLayerSpec

    /** Seconds since the start time that playback has already covered. */
    private var played = 0f
    private val sections = SectionClock()
    private val anchored = AnchoredClock()
    private var currentTime = 0f
    private var currentWeight = 0f

    override val time: Float get() = currentTime
    override var finished: Boolean = false
        private set

    /** Another start time or animation id is another playback, so it gets a fresh layer. */
    override fun accepts(spec: AnimatorLayerSpec): Boolean =
        spec is ClipAnimationLayerSpec && spec.startGameTime == clip.startGameTime && spec.animation == clip.animation

    override fun nextAge(context: AnimatorEvaluationContext): Float =
        clip.startGameTime?.let { context.secondsSince(it).coerceAtLeast(0f) } ?: super.nextAge(context)

    override fun weight(context: AnimatorEvaluationContext): Float = super.weight(context).also { currentWeight = it }

    override fun sample(target: PoseTarget, context: AnimatorEvaluationContext): LayerPose? {
        val animation = target.resolveAnimation(clip.animation, context.isClientSide) ?: return null
        val speed = evaluator.float(clip.speed, context, 1f)
        val authored = animation.asset

        val motion = context.playedMotion(authored, target)
        val over = when {
            authored != null && (clip.startGameTime != null || clip.anchorGameTime != null) -> {
                val pace = speed.coerceAtLeast(MIN_SPEED)
                val stepped = anchored.advance(clip, authored, context, pace, motion) {
                    evaluator.condition(it, context)
                }
                currentTime = stepped.coerceIn(0f, authored.duration)
                (stepped - authored.duration) / pace
            }
            authored != null && authored.hasRules -> {
                val stepped = sections.advance(authored, step(context) * speed, clip.playMode, motion) {
                    evaluator.condition(it, context)
                }
                currentTime = stepped.coerceAtMost(authored.duration)
                (stepped - authored.duration) / speed.coerceAtLeast(MIN_SPEED)
            }
            else -> {
                currentTime = playback.advance(animation.duration, clip.playMode, speed, step(context))
                playback.collect(motion)
                if (playback.ended) playback.endElapsed else null
            }
        }
        val fadeOut = fadeOutScale(context, over)
        if (fadeOut <= 0f) {
            // Deliver the final authored keys once. A faded layer must not jump back to full weight.
            if (authored != null && !finished && clip.stopAtGameTime == null && clip.fadeOut <= 0f) {
                AnimationNla.collectMoments(authored, currentTime, currentWeight, target, context.isClientSide, context.animations)
                if (motion != null) {
                    finished = true
                    return LayerPose(AnimationPose().also { it.motion = motion.delta })
                }
            }
            finished = true
            return null
        }
        val sampleTime = currentTime
        val allowed = mask(target)
        return LayerPose(
            pose = animation.sampleAt(target, context, sampleTime, allowed, currentWeight * fadeOut).also {
                if (motion != null) it.motion = motion.delta
            },
            weightScale = fadeOut,
            reference = clip.referencePose?.let { target.resolveAnimation(it, context.isClientSide) }
                ?.samplePose(target, 0f, allowed, context.molang),
        )
    }

    private fun step(context: AnimatorEvaluationContext): Float {
        val start = clip.startGameTime ?: return context.deltaTime
        val elapsed = context.secondsSince(start)
        if (elapsed <= played) return 0f
        return (elapsed - played).also { played = elapsed }
    }

    private fun fadeOutScale(context: AnimatorEvaluationContext, over: Float?): Float {
        val elapsed = clip.stopAtGameTime?.let(context::secondsSince)
            ?: over?.takeIf { clip.playMode == AnimationPlayMode.Once && clip.removeOnEnd }
            ?: return 1f
        if (elapsed < 0f) return 1f
        if (clip.fadeOut <= 0f) return 0f
        return (1f - elapsed / clip.fadeOut).coerceIn(0f, 1f)
    }

    private companion object {
        const val MIN_SPEED = 0.01f
    }
}

/** Poses named bones/nodes straight from expressions, without any clip behind them. */
class ProceduralLayer(procedural: ProceduralLayerSpec) : SpecLayer(procedural) {
    private val procedural: ProceduralLayerSpec get() = spec as ProceduralLayerSpec

    override fun accepts(spec: AnimatorLayerSpec): Boolean = spec is ProceduralLayerSpec

    override fun sample(target: PoseTarget, context: AnimatorEvaluationContext): LayerPose {
        val allowed = mask(target)
        val pose = AnimationPose()

        procedural.transforms.forEach { transform ->
            val node = target.nodeIndex(transform.bone) ?: return@forEach
            if (node !in allowed) return@forEach
            val bone = pose.bone(node)
            transform.translation?.let { bone.translation = evaluator.vector(it, context) }
            transform.rotation?.let { rotation ->
                val euler = evaluator.vector(rotation, context)
                bone.rotation = QuatF(euler.z.deg, Vec3f.Z_AXIS) * QuatF(euler.y.deg, Vec3f.Y_AXIS) * QuatF(
                    euler.x.deg, Vec3f.X_AXIS
                )
            }
            transform.scale?.let { bone.scale = evaluator.vector(it, context) }
        }

        return LayerPose(pose)
    }
}

/** Where playback of one clip currently is, and which way it is going. */
class ClipPlayback {
    private var spanStart = 0f
    private var spanEnd = 0f
    private var mode = AnimationPlayMode.Once

    internal fun collect(motion: PlayedMotion?, scale: Float = 1f, backwards: Boolean = false) {
        if (motion == null) return
        fun sample(t: Float) = (if (backwards) 1f - t else t) * scale
        motion.span(sample(spanStart), sample(spanEnd), mode)
    }

    var time: Float = 0f
        private set
    var reversed: Boolean = false
        private set
    var ended: Boolean = false
        private set

    /** Seconds spent past the end of a one-shot clip, which is what its fade-out is measured against. */
    var endElapsed: Float = 0f
        private set

    /** Back to the first frame, which is where a state starts every time it is entered. */
    fun reset() {
        spanStart = 0f
        spanEnd = 0f
        time = 0f
        reversed = false
        ended = false
        endElapsed = 0f
    }

    fun advance(duration: Float, playMode: AnimationPlayMode, speed: Float, deltaTime: Float): Float {
        mode = playMode
        spanStart = if (reversed && mode == AnimationPlayMode.PingPong) 2f * duration - time else time
        spanEnd = spanStart
        if (duration <= 0f) {
            ended = playMode == AnimationPlayMode.Once
            if (ended) endElapsed += deltaTime.coerceAtLeast(0f)
            return 0f
        }
        if (ended && playMode == AnimationPlayMode.Once) {
            endElapsed += deltaTime.coerceAtLeast(0f)
            return duration
        }

        spanEnd += speed * deltaTime
        val rawTime = time + speed * deltaTime * if (reversed) -1f else 1f
        val result = wrapTime(rawTime, duration, playMode, reversed)
        time = result.time
        reversed = result.reversed
        ended = result.ended
        endElapsed = if (playMode == AnimationPlayMode.Once && result.ended) {
            if (speed > 0f) (rawTime - duration).coerceAtLeast(0f) / speed else 0f
        } else {
            0f
        }
        return result.sampleTime
    }
}

internal data class WrappedTime(
    val time: Float,
    val sampleTime: Float,
    val reversed: Boolean,
    val ended: Boolean,
)

internal fun wrapTime(time: Float, duration: Float, playMode: AnimationPlayMode, reversed: Boolean): WrappedTime =
    when (playMode) {
        AnimationPlayMode.Once -> {
            val clamped = time.coerceIn(0f, duration)
            WrappedTime(clamped, clamped, reversed = false, ended = time >= duration)
        }

        AnimationPlayMode.Loop -> {
            val wrapped = time.modPositive(duration)
            WrappedTime(wrapped, wrapped, reversed = false, ended = false)
        }

        AnimationPlayMode.ClampForever -> {
            val clamped = time.coerceIn(0f, duration)
            WrappedTime(clamped, clamped, reversed = false, ended = false)
        }

        AnimationPlayMode.PingPong -> {
            val period = duration * 2f
            val phase = (if (reversed) period - time else time).modPositive(period)
            if (phase <= duration) WrappedTime(phase, phase, reversed = false, ended = false)
            else WrappedTime(period - phase, period - phase, reversed = true, ended = false)
        }
    }

private fun Float.modPositive(divisor: Float): Float = (this % divisor + divisor) % divisor
