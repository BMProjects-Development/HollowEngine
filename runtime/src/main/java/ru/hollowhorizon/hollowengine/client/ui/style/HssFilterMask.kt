package ru.hollowhorizon.hollowengine.client.ui.style

import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterMask.Input
import ru.hollowhorizon.hollowengine.common.ui.scene.TextureSource

/** masked(blur(4px), image("example:mask.png"), luminance, invert, 10%, 90%) */
internal fun parseApplicationMask(parts: List<String>): UiFilterMask {
    val value = parts.first()
    val options = parts.drop(1).toMutableList()
    val input = if (value == "source-alpha") Input.SourceAlpha else {
        val (name, args) = parseValueFunctions(value).single()
        when (name) {
            "linear-gradient", "radial-gradient" -> Input.Gradient(parseLinearMask(args), name == "radial-gradient")
            "image", "url" -> {
                val channel = MaskChannel.entries.firstOrNull { it.name.equals(options.firstOrNull(), true) }
                if (channel != null) options.removeAt(0)
                Input.Image(TextureSource.Asset(parseImageSource(value)), channel ?: MaskChannel.ALPHA)
            }
            else -> throw IllegalArgumentException("Expected a gradient, image or source-alpha")
        }
    }
    val invert = options.remove("invert")
    require(options.isEmpty() || options.size == 2) { "Expected both lower and upper mask limits" }
    return if (options.isEmpty()) UiFilterMask(input, invert)
        else UiFilterMask(input, invert, parseFilterAmount(options[0]), parseFilterAmount(options[1]))
}
