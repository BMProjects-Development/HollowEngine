package ru.hollowhorizon.hollowengine.client.models.internal.animator

/**
 * Standard priority bands for [PoseContributor] stages on a model's [PosePipeline].
 * Custom contributors (for example procedural animation or addon physics) may use any integer priority.
 */
object PosePriorities {
    const val ANIMATOR = 0
    const val EXTRA_LAYERS = 100
    const val MONTAGE = 200
    const val PROCEDURAL = 300
    const val RIG_POSE = 400
    const val CONSTRAINT = 500
    const val IK = 600
    const val PHYSICS = 700
}

/** One evaluation stage in a [PosePipeline], ordered by ascending [priority]. */
interface PoseContributor {
    val priority: Int
    val isActive: Boolean get() = true
    val keepsPoseLive: Boolean get() = isActive
    fun evaluate(target: PoseTarget, context: AnimatorEvaluationContext)
}

fun poseContributor(
    priority: Int,
    isActive: () -> Boolean = { true },
    keepsPoseLive: () -> Boolean = isActive,
    evaluate: (PoseTarget, AnimatorEvaluationContext) -> Unit,
): PoseContributor = object : PoseContributor {
    override val priority: Int get() = priority
    override val isActive: Boolean get() = isActive()
    override val keepsPoseLive: Boolean get() = keepsPoseLive()
    override fun evaluate(target: PoseTarget, context: AnimatorEvaluationContext) = evaluate(target, context)
}

/**
 * Extensible priority-ordered animation and procedural pose pipeline for one model instance.
 */
class PosePipeline {
    private val contributors = LinkedHashMap<Any, PoseContributor>()
    private var ordered: List<PoseContributor>? = null

    val variables: MutableMap<String, Float> = HashMap()
    private var lastTicks: Float = Float.NaN

    var revision: Int = 0
        private set

    fun register(key: Any, contributor: PoseContributor) {
        contributors[key] = contributor
        ordered = null
        revision++
    }

    fun unregister(key: Any) {
        if (contributors.remove(key) != null) {
            ordered = null
            revision++
        }
    }

    fun clear() {
        if (contributors.isEmpty()) return
        contributors.clear()
        ordered = null
        revision++
    }

    fun markDirty() {
        revision++
    }

    val isEmpty: Boolean get() = contributors.values.none { it.keepsPoseLive }

    fun evaluate(target: PoseTarget, context: AnimatorEvaluationContext) {
        context.modelVariables = variables
        context.variableDefaults = target.molangDefaults
        context.temporaries.clear()
        context.deltaTime = deltaSeconds(context.time)
        context.montages.clear()
        if (contributors.isEmpty()) return
        val snapshot = ordered ?: contributors.values.sortedBy { it.priority }.also { ordered = it }
        for (contributor in snapshot) {
            if (contributor.isActive) contributor.evaluate(target, context)
        }
    }

    fun resetTiming() {
        lastTicks = Float.NaN
        variables.clear()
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
