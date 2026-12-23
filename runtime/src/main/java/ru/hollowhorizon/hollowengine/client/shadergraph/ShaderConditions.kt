package ru.hollowhorizon.hollowengine.client.shadergraph

import kotlinx.serialization.Serializable

@Serializable
enum class ShaderComparison(val symbol: String) {
    LESS("<"), LESS_EQUAL("≤"), EQUAL("="), NOT_EQUAL("≠"), GREATER_EQUAL("≥"), GREATER(">");

    fun matches(input: Float, threshold: Float): Boolean = when (this) {
        LESS -> input < threshold
        LESS_EQUAL -> input <= threshold
        EQUAL -> input == threshold
        NOT_EQUAL -> input != threshold
        GREATER_EQUAL -> input >= threshold
        GREATER -> input > threshold
    }
}

@Serializable
data class ShaderCondition(
    val property: String,
    val operator: ShaderComparison = ShaderComparison.GREATER,
    val value: Float = 0f,
)

/** Conditions gate editing and texture requests. They never rewrite stored values or animation keys. */
internal class ShaderConditions(properties: List<ShaderGraphProperty>) {
    private val byName = properties.associateBy { it.name }
    private val invalid = buildSet {
        for (property in properties) {
            if (property.conditions.any { !it.value.isFinite() || !canUse(property.name, it.property) }) {
                add(property.name)
            }
        }
    }

    fun canUse(target: String, driver: String): Boolean {
        val source = byName[driver] ?: return false
        if (driver == target || source.type != ShaderType.FLOAT || driver.isBlank()) return false
        if (source.conditions.isEmpty()) return true
        val visited = mutableSetOf<String>()
        fun referencesTarget(name: String): Boolean =
            name == target || visited.add(name) && byName[name]?.conditions.orEmpty().any { referencesTarget(it.property) }
        return !referencesTarget(driver)
    }

    fun invalid(name: String) = name in invalid

    /** Missing, invalid or not yet sampled drivers must not discard a potentially required input. */
    fun active(name: String, arguments: Map<String, Float>, pending: Set<String> = emptySet()): Boolean {
        val property = byName[name] ?: return true
        if (property.conditions.isEmpty() || invalid(name)) return true
        var matches = true
        for (condition in property.conditions) {
            val driver = condition.property
            if (driver in pending) return true
            val input = arguments[driver] ?: byName[driver]?.default?.firstOrNull() ?: 0f
            if (!input.isFinite()) return true
            if (!condition.operator.matches(input, condition.value)) matches = false
        }
        return matches
    }
}
