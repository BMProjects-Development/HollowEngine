package ru.hollowhorizon.hollowengine.client.ui.style

import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterEffect.*
import kotlin.reflect.KClass
import ru.hollowhorizon.hollowengine.client.ui.material as buildMaterial
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionPoints
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.generated.Assets

/** Only effects with a shorthand or a dedicated editor need a descriptor. Other presets come from filterLabel. */
private class FilterPreset<T : UiFilterEffect>(
    val type: KClass<T>,
    val path: String,
    val function: String,
    val argument: String,
    val backdrop: Boolean = true,
    val parse: (String) -> T,
    private val lower: (String, T) -> Shader,
) {
    fun lower(value: T) = lower(path, value)
    val example get() = "$function($argument)"
}

/** A positional HSS shorthand for an existing material. Register before compiling stylesheets. */
class HssFilterAlias(
    val function: String,
    val material: String,
    val arguments: List<String>,
    val exampleArguments: String,
) {
    init {
        require(function.matches(Regex("[a-z][a-z0-9-]*")) && !UiFilterPresets.reserved(function))
        require(material.isNotBlank() && arguments.all(String::isNotBlank) && arguments.distinct().size == arguments.size)
    }

    internal fun parse(value: String): Shader {
        val values = if (value.isBlank()) emptyList() else splitTopLevel(value, ',').map(String::trim)
        require(values.size <= arguments.size) { "Too many arguments for $function()" }
        return buildMaterial(material) {
            for ((index, value) in values.withIndex()) argument(arguments[index], value)
        }
    }

    companion object {
        val point = ExtensionPoints.create<HssFilterAlias>("hollowengine:ui/filter_aliases".rl)
    }
}

internal object UiFilterPresets {
    private val gray = FilterPreset(Grayscale::class, Assets.Hollowengine.Materials.Ui.GRAYSCALE_ID,
        "grayscale", "1", parse = { Grayscale(parseFilterAmount(it)) }) { path, it ->
        Shader(path, arguments = mapOf("Amount" to it.amount.coerceIn(0f, 1f)))
    }
    private val blur = FilterPreset(Blur::class, Assets.Hollowengine.Materials.Ui.BLUR_ID,
        "blur", "4px", parse = { Blur(parseScalar(it).coerceAtLeast(0f)) }) { path, it ->
        Shader(path, arguments = mapOf("Radius" to it.radius))
    }
    private val mask = FilterPreset(LinearMask::class, Assets.Hollowengine.Materials.Ui.LINEAR_MASK_ID,
        "linear-gradient", "90deg, transparent, white", backdrop = false, parse = ::parseLinearMask) { path, it ->
        Shader(path, arguments = mapOf("Angle" to it.angle, "Count" to it.stops.size.toFloat()))
    }

    private val entries = listOf(gray, blur, mask)
    private val paths = entries.associateBy { it.path }
    private val functions = entries.associateBy { it.function }
    private val types = entries.associateBy { it.type }
    val examples = entries.map { it.example }

    fun create(path: String): UiFilterEffect {
        val preset = paths[path] ?: return Shader(path)
        return preset.parse(preset.argument)
    }

    fun reserved(name: String) = name == "shader" || name == "masked" || name == "none" || name in functions

    fun parse(name: String, args: String): UiFilterEffect {
        if (name == "shader") return parseMaterial(args)
        return functions[name]?.parse(args) ?: HssFilterAlias.point.extensions
            .firstOrNull { it.function == name }?.parse(args)
            ?: throw IllegalArgumentException("Unknown filter '$name'")
    }

    fun supportsBackdrop(path: String) = paths[path]?.backdrop != false
    fun path(effect: UiFilterEffect) = if (effect is Shader) effect.name else types.getValue(effect::class).path

    fun material(effect: Grayscale) = gray.lower(effect)
    fun material(effect: LinearMask) = mask.lower(effect)
    fun blurMaterial(radius: Float, x: Float, y: Float) =
        blur.lower(Blur(radius)).copy(vectors = mapOf("Direction" to listOf(x, y)))
}

internal val UiFilterEffect.graphPath: String get() = UiFilterPresets.path(this)
