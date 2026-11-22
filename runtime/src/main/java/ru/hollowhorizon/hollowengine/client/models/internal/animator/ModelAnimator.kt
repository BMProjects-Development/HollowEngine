package ru.hollowhorizon.hollowengine.client.models.internal.animator

import ru.hollowhorizon.hollowengine.common.models.Animator
import ru.hollowhorizon.hollowengine.common.models.AnimatorLayerSpec

/**
 * Composes [extraLayers] on top of [base]; layers with matching ids replace those in [base].
 */
fun composeAnimator(base: Animator?, extraLayers: List<AnimatorLayerSpec>): Animator? {
    if (extraLayers.isEmpty()) return base
    val merged = LinkedHashMap<String, AnimatorLayerSpec>()
    base?.layers?.forEach { merged[it.id] = it }
    extraLayers.forEach { merged[it.id] = it }
    return Animator(layers = merged.values.toList(), layout = base?.layout.orEmpty())
}

/**
 * Animator for one model instance: a stack of layers, blended in priority order.
 */
class ModelAnimator {
    private val specLayers = LinkedHashMap<String, SpecLayer>()
    private val clientLayers = LinkedHashMap<String, AnimationLayer>()
    private var model: Animator? = null
    private var lastTicks: Float = Float.NaN
    private val variables = HashMap<String, Float>()

    /**
     * Sets the layers this animator runs. Layers are reconciled by id, so playback survives an
     * update that leaves a layer's spec alone.
     */
    fun configure(model: Animator?) {
        if (this.model == model) return
        this.model = model
        model?.layers?.let(AnimatorExpressionEvaluator::prepare)

        val specs = LinkedHashMap<String, AnimatorLayerSpec>()
        model?.layers?.forEach { specs[it.id] = it }
        val rebuilt = LinkedHashMap<String, SpecLayer>(specs.size)
        specs.values.forEach { spec ->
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

    /**
     * Poses [target]'s nodes for this frame.
     */
    fun applyTo(target: PoseTarget, context: AnimatorEvaluationContext) {
        context.modelVariables = variables
        context.variableDefaults = target.molangDefaults
        context.temporaries.clear()
        context.deltaTime = deltaSeconds(context.time)
        context.montages.clear()
        if (isEmpty) return

        val layers = (specLayers.values + clientLayers.values).sortedBy { it.priority }
        layers.forEach { layer ->
            val weight = layer.weight(context)
            if (weight <= 0f) return@forEach

            val sampled = layer.sample(target, context) ?: return@forEach
            val finalWeight = weight * sampled.weightScale
            if (finalWeight <= 0f) return@forEach

            target.apply(sampled.pose, layer.blendMode, finalWeight, sampled.reference)
        }

        specLayers.values.removeIf(AnimationLayer::finished)
        clientLayers.values.removeIf(AnimationLayer::finished)
    }

    /**
     * Seconds since the last frame, from the tick clock.
     */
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
