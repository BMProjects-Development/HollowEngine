package ru.hollowhorizon.hollowengine.client.ui.style

import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.common.utils.Color

internal fun parseMaterial(args: String): UiFilterEffect.Shader {
    val parts = splitValueTokens(args, ',')
    val name = unquote(requireNotNull(parts.firstOrNull()) { "Missing material" }.text)
    require(name.isNotBlank()) { "Missing material" }
    return material(name) {
        for (part in parts.drop(1)) {
            val key = part.text.substringBefore(':').trim()
            val value = part.text.substringAfter(':', "").trim()
            require(value.isNotEmpty()) { "Expected a named shader argument" }
            argument(key, value)
        }
    }
}

internal fun UiMaterialBuilder.argument(key: String, value: String) {
    val function = value.substringBefore('(')
    when {
        function in listOf("vec2", "vec3", "vec4") -> {
            val elements = functionArgs(value, function).map { it.trim().toFloat() }
            require(elements.size == function.last().digitToInt()) { "Wrong number of components in $function" }
            vector(key, elements)
        }
        function == "image" || function == "url" -> texture(key, parseImageSource(value))
        value.toFloatOrNull() != null -> float(key, value.toFloat())
        else -> color(key, parseColor(value))
    }
}

internal fun UiFilterEffect.Shader.problems(graph: ShaderGraph): Map<String, String> = buildMap {
    fun checkType(key: String, accepts: (ShaderType) -> Boolean) {
        val property = graph.property(key)
        if (property == null) put(key, "Unknown material property '$key'")
        else if (!accepts(property.type)) put(key, "Expected ${property.type.glsl} for '$key'")
    }
    for ((key, binding) in bindings) checkType(key, binding::accepts)
    for (key in arguments.keys) checkType(key) { it == ShaderType.FLOAT }
    for ((key, vector) in vectors) checkType(key) { it.isVector && it.width == vector.size }
    for (key in textures.keys + providers.keys) checkType(key) { it == ShaderType.TEXTURE }
    for (key in colors.keys) checkType(key) { it == ShaderType.VEC3 || it == ShaderType.VEC4 || it == ShaderType.COLOR }
}

internal fun interpolateMaterial(
    from: UiFilterEffect.Shader,
    to: UiFilterEffect.Shader,
    progress: Float,
    graph: ShaderGraph? = ShaderMaterials.read(from.name),
): UiFilterEffect.Shader {
    if (progress >= 1f) return to
    if (progress <= 0f || from.name != to.name) return from
    fun mix(a: Float, b: Float) = a + (b - a) * progress
    fun defaults(key: String) = graph?.property(key)?.defaults()
    val numbers = from.arguments.toMutableMap()
    for (key in from.arguments.keys + to.arguments.keys) {
        val a = from.arguments[key] ?: defaults(key)?.firstOrNull() ?: continue
        val b = to.arguments[key] ?: defaults(key)?.firstOrNull() ?: continue
        numbers[key] = mix(a, b)
    }
    val vectors = from.vectors.toMutableMap()
    val colors = from.colors.toMutableMap()
    fun List<Float>.color() = Color(get(0), get(1), get(2), getOrNull(3) ?: 1f)
    for (key in from.colors.keys + to.colors.keys) {
        fun value(effect: UiFilterEffect.Shader) = effect.colors[key] ?:
            (effect.vectors[key] ?: defaults(key))?.takeIf { it.size in 3..4 }?.color()
        val a = value(from) ?: continue
        val b = value(to) ?: continue
        colors[key] = a.interpolate(b, progress)
        vectors.remove(key)
    }
    for (key in from.vectors.keys + to.vectors.keys) {
        if (key in colors) continue
        val a = from.vectors[key] ?: defaults(key) ?: continue
        val b = to.vectors[key] ?: defaults(key) ?: continue
        if (a.size == b.size) vectors[key] = a.indices.map { mix(a[it], b[it]) }
    }
    return from.copy(arguments = numbers, vectors = vectors, colors = colors)
}
