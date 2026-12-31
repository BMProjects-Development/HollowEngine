package ru.hollowhorizon.hollowengine.common.animation

import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimationDeclarations
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimationExpressionLanguage
import ru.hollowhorizon.hollowengine.client.models.internal.animator.animationLanguage
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.common.utils.expressions.Declarations
import ru.hollowhorizon.hollowengine.common.utils.expressions.Expression
import ru.hollowhorizon.hollowengine.common.utils.expressions.FloatExpression

/** Named inputs are local to a driver. Built-ins keep precedence, e.g. time vs input.time. */
internal fun driverLanguage(names: Set<String>) = animationLanguage(AnimationDeclarations + Declarations<AnimatorEvaluationContext> {
    val inputs = struct<AnimatorEvaluationContext>("inputs") {
        for (name in names) float(name) { it.driverInputs.getValue(name) }
    }
    property("input", inputs) { it }
    receiver("input")
})

/** Compiled once per immutable channel. Never retains a player or an entity. */
internal class ChannelFormula(source: String, language: Expression<AnimatorEvaluationContext> = AnimationExpressionLanguage) {
    private val evaluate: FloatExpression<AnimatorEvaluationContext>?
    val error: String?

    init {
        val baked = language.bake(source)
        error = baked.diagnostics.takeIf { it.isNotEmpty() }?.joinToString()
        evaluate = if (error == null) baked.asFloat() else null
    }

    fun sample(context: AnimatorEvaluationContext): Float? = evaluate?.eval(context)?.takeIf(Float::isFinite)
}

internal inline fun <T> AnimatorEvaluationContext.withChannels(
    time: Float, elapsed: Float, duration: Float, weight: Float, inputs: Map<String, Float> = emptyMap(),
    action: () -> T,
): T {
    val previousTime = channelTime
    val previousElapsed = channelElapsed
    val previousDuration = channelDuration
    val previousWeight = channelWeight
    val previousInputs = driverInputs
    channelTime = time
    channelElapsed = elapsed
    channelDuration = duration
    channelWeight = weight
    driverInputs = inputs
    return try {
        action()
    } finally {
        channelTime = previousTime
        channelElapsed = previousElapsed
        channelDuration = previousDuration
        channelWeight = previousWeight
        driverInputs = previousInputs
    }
}

/** Resolve expressions before NLA mixing so normal channel weighting and restoration apply. */
internal fun AnimationAsset.evaluateChannels(
    time: Float, elapsed: Float, weight: Float, evaluation: AnimatorEvaluationContext?,
): AnimationAsset {
    if (!hasExpressions) return this
    val context = evaluation ?: AnimatorEvaluationContext()
    fun resolve(channels: List<TrackCurve>): List<TrackCurve> = channels.map { curve ->
        if (!curve.visible || curve.expression.isBlank()) return@map curve
        val value = curve.formula.sample(context)
        if (value == null) curve.copy(visible = false, expression = "")
        else curve.copy(keys = listOf(CurveKey(value = value)), expression = "")
    }
    return context.withChannels(time, elapsed, duration, weight) {
        copy(
            nodes = nodes.map { if (it.curves.any { c -> c.expression.isNotBlank() }) it.copy(curves = resolve(it.curves)) else it },
            properties = properties.map { if (it.curves.any { c -> c.expression.isNotBlank() }) it.copy(curves = resolve(it.curves)) else it },
        )
    }
}
