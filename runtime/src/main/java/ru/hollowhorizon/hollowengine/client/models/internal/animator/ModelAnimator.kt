package ru.hollowhorizon.hollowengine.client.models.internal.animator

import ru.hollowhorizon.hollowengine.common.models.Animator
import ru.hollowhorizon.hollowengine.common.models.AnimatorLayerSpec
import ru.hollowhorizon.hollowengine.common.models.LayerBlendMode

/**
 * Animator for one layer stack: reconciles [AnimatorLayerSpec]s by id and contributes them to a pose frame.
 */
class ModelAnimator {
    private val specLayers = LinkedHashMap<String, SpecLayer>()
    private val completed = HashMap<String, AnimatorLayerSpec>()
    private val clientLayers = LinkedHashMap<String, AnimationLayer>()
    private var model: Animator? = null
    private var configuredLayers: List<AnimatorLayerSpec> = emptyList()
    private var lastTicks: Float = Float.NaN
    private val variables = HashMap<String, Float>()

    /**
     * Sets the layers this animator runs from [model]. Layers are reconciled by id, so playback survives an
     * update that leaves a layer's spec alone.
     */
    fun configure(model: Animator?) {
        if (this.model == model) return
        this.model = model
        configureLayers(model?.layers.orEmpty())
    }

    /** Configures an explicit list of [AnimatorLayerSpec]s directly, reconciling active runtime layers by id. */
    fun configureLayers(layers: List<AnimatorLayerSpec>) {
        if (configuredLayers == layers && specLayers.size + completed.size == layers.size) return
        configuredLayers = layers
        if (layers.isNotEmpty()) AnimatorExpressionEvaluator.prepare(layers)

        val specs = LinkedHashMap<String, AnimatorLayerSpec>(layers.size)
        layers.forEach { specs[it.id] = it }
        completed.entries.removeIf { (id, spec) -> specs[id] != spec }
        val rebuilt = LinkedHashMap<String, SpecLayer>(specs.size)
        specs.values.forEach { spec ->
            if (spec.id in completed) return@forEach
            val existing = specLayers[spec.id]?.takeIf { it.reconfigure(spec) }
            rebuilt[spec.id] = existing ?: AnimatorLayerFactories.create(spec) ?: return@forEach
        }
        specLayers.clear()
        specLayers.putAll(rebuilt)
    }

    /** Adds a layer the server knows nothing about; replaces one with the same id. */
    fun add(layer: AnimationLayer) {
        clientLayers[layer.id] = layer
    }

    fun remove(id: String) {
        clientLayers.remove(id)
    }

    /** Where a layer is inside its animation, for progress bars and the editor. */
    fun layerTime(id: String): Float? = (specLayers[id] ?: clientLayers[id] as? SpecLayer)?.time

    val isEmpty: Boolean get() = specLayers.isEmpty() && clientLayers.isEmpty()

    /** Exposes this animator as an extensible stage in a [PosePipeline]. */
    fun asContributor(priority: Int): PoseContributor =
        poseContributor(priority, isActive = { !isEmpty }) { target, context ->
            if (context.sceneSample == null) applyTo(target, context, prepareContext = false)
        }

    /**
     * Poses [target]'s nodes for this frame.
     *
     * Pass [prepareContext] = false when invoked as part of a shared [PosePipeline] frame that already
     * initialized variables, delta time, and active montages.
     */
    fun applyTo(target: PoseTarget, context: AnimatorEvaluationContext, prepareContext: Boolean = true) {
        if (prepareContext) {
            context.modelVariables = variables
            context.variableDefaults = target.molangDefaults
            context.temporaries.clear()
            context.deltaTime = deltaSeconds(context.time)
            context.animations.clear()
        }
        if (isEmpty) return

        val layers = (specLayers.values + clientLayers.values).sortedBy { it.priority }
        layers.forEach { layer ->
            val weight = layer.weight(context)
            if (weight <= 0f) return@forEach

            val first = context.animations.size
            val sampled = layer.sample(target, context)
            if (layer.blendMode == LayerBlendMode.Additive) {
                for (i in first until context.animations.size) context.animations[i].additive = true
            }
            if (sampled == null) return@forEach
            val finalWeight = weight * sampled.weightScale
            if (finalWeight <= 0f) return@forEach
            if (layer !is ClipLayer) for (i in first until context.animations.size) context.animations[i].audioWeight *= finalWeight

            context.motionFrame?.let { frame ->
                val motion = sampled.pose.motion
                frame.add(if (layer is SpecLayer) motion.maskedBy(layer.spec.mask) else motion, finalWeight, layer.blendMode)
            }
            target.apply(sampled.pose, layer.blendMode, finalWeight, sampled.reference)
        }

        specLayers.values.removeIf { layer ->
            if (layer.finished) completed[layer.id] = layer.spec
            layer.finished
        }
        clientLayers.values.removeIf(AnimationLayer::finished)
    }

    private fun deltaSeconds(nowTicks: Float): Float {
        val previous = lastTicks
        lastTicks = nowTicks
        if (previous.isNaN()) return 0f
        return ((nowTicks - previous) / TICKS_PER_SECOND).coerceIn(0f, 1f)
    }

    private companion object {
        const val TICKS_PER_SECOND = 20f
    }
}
