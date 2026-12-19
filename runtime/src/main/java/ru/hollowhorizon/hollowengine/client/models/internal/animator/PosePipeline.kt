package ru.hollowhorizon.hollowengine.client.models.internal.animator

/**
 * Standard priority bands for [PoseContributor] stages on a model's [PosePipeline].
 * Custom contributors (for example procedural animation or addon physics) may use any integer priority.
 */
object PosePriorities {
    const val ANIMATOR = 0
    const val EXTRA_LAYERS = 100
    const val BOUND_ANIMATION = 150
    const val SCENE_POSE = 200
    const val PROCEDURAL = 300
    const val CONSTRAINT = 400
    const val IK = 500
    const val PHYSICS = 600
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

    fun prepare(target: PoseTarget, context: AnimatorEvaluationContext) {
        context.modelVariables = if (context.sceneSample == null) variables else null
        context.variableDefaults = target.molangDefaults
        context.temporaries.clear()
        context.deltaTime = if (context.sceneSample == null && context.refreshSide == null) deltaSeconds(context.time) else 0f
        context.animations.clear()
    }

    fun evaluateRange(
        target: PoseTarget,
        context: AnimatorEvaluationContext,
        minPriority: Int = Int.MIN_VALUE,
        maxPriority: Int = Int.MAX_VALUE,
    ) {
        if (contributors.isEmpty()) return
        val snapshot = ordered ?: contributors.values
            .sortedBy { it.priority }.also { ordered = it }
        for (contributor in snapshot) {
            val priority = contributor.priority
            if (priority < minPriority) continue
            if (priority > maxPriority) break
            if (contributor.isActive) contributor.evaluate(target, context)
        }
    }

    fun evaluate(target: PoseTarget, context: AnimatorEvaluationContext) {
        prepare(target, context)
        evaluateRange(target, context)
    }

    fun resetTiming() {
        lastTicks = Float.NaN
        variables.clear()
    }

    private fun deltaSeconds(nowTicks: Float): Float {
        val previous = lastTicks
        if (previous.isNaN()) {
            lastTicks = nowTicks
            return 0f
        }
        val diff = nowTicks - previous
        if (diff <= 0f) return 0f
        lastTicks = nowTicks
        return (diff / TICKS_PER_SECOND).coerceIn(0f, 1f)
    }

    private companion object {
        const val TICKS_PER_SECOND = 20f
    }
}
