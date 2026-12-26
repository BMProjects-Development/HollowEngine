package ru.hollowhorizon.hollowengine.client

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.ui.HollowUiResourceAccess
import ru.hollowhorizon.hollowengine.client.ui.style.HssImports
import ru.hollowhorizon.hollowengine.client.ui.style.HssScope
import ru.hollowhorizon.hollowengine.client.ui.style.parseColor
import ru.hollowhorizon.hollowengine.client.ui.style.parseHss
import ru.hollowhorizon.hollowengine.common.utils.Color

/** Analysis workers and UI surfaces share one immutable palette per resource revision. */
internal object SyntaxPalette {
    private val location = ResourceLocation.parse("hollowengine:ui/styles/syntax.hss")
    private data class Snapshot(val revision: Long, val colors: Map<String, Color>)

    @Volatile
    private var cached: Snapshot? = null

    operator fun get(name: String): Color {
        val revision = HollowUiResourceAccess.version(location)
        val snapshot = cached?.takeIf { it.revision == revision } ?: reload()
        return snapshot.colors[name] ?: Color.WHITE
    }

    @Synchronized
    private fun reload(): Snapshot {
        val revision = HollowUiResourceAccess.version(location)
        cached?.takeIf { it.revision == revision }?.let { return it }
        val colors = try {
            val source = requireNotNull(HssImports.reader.read(location.toString()))
            val scope = HssScope.of(parseHss(source))
            scope.variables.filterKeys { it.startsWith("syntax-") || it.startsWith("markdown-source-") }
                .mapValues { (_, variable) ->
                    val color = parseColor(scope.substitute(variable.value))
                    Color(color.red, color.green, color.blue, color.alpha)
                }
        } catch (error: Exception) {
            HollowEngine.LOGGER.warn("Could not reload syntax colors from '{}'", location, error)
            cached?.colors.orEmpty()
        }
        return Snapshot(revision, colors).also { cached = it }
    }
}

object HighlightTheme {
    val COMMENT get() = SyntaxPalette["syntax-comment"]
    val TODO_COMMENT get() = SyntaxPalette["syntax-todo-comment"]
    val KEYWORD get() = SyntaxPalette["syntax-keyword"]
    val STRING get() = SyntaxPalette["syntax-string"]
    val PROPERTY_IDENTIFIER get() = SyntaxPalette["syntax-property-identifier"]
    val EXTENSION_RECEIVER get() = SyntaxPalette["syntax-extension-receiver"]
    val ANNOTATION get() = SyntaxPalette["syntax-annotation"]
    val VALUE_ARGUMENT_NAME get() = SyntaxPalette["syntax-value-argument-name"]
    val NAME_REFERENCE get() = SyntaxPalette["syntax-name-reference"]
    val NUMERIC_LITERAL get() = SyntaxPalette["syntax-numeric-literal"]
    val PARAMETER get() = SyntaxPalette["syntax-parameter"]
    val TOP_LEVEL get() = SyntaxPalette["syntax-top-level"]

    val VARIABLE get() = SyntaxPalette["syntax-variable"]
    val CLASS get() = SyntaxPalette["syntax-class"]
    val INTERFACE get() = SyntaxPalette["syntax-interface"]
    val FUNCTION get() = SyntaxPalette["syntax-function"]
    val METHOD get() = SyntaxPalette["syntax-method"]

    /** Fallback for a DSL builder whose marker annotation could not be named. */
    val DSL_MARKER get() = SyntaxPalette["syntax-dsl-marker"]

    val DEFAULT get() = SyntaxPalette["syntax-default"]

    fun dslMarkerArgb(markerFqName: String): Int {
        val hue = ((markerFqName.hashCode().toLong() and 0xFFFFFFFFL) % 360L).toFloat()
        return hsvToArgb(hue, DslMarkerSaturation, DslMarkerValue)
    }

    /**
     * The color of slot [index] of a set of things told apart by color. Each slot turns the hue by the golden angle,
     * so neighboring slots are always far apart, however many there are.
     */
    fun paletteArgb(index: Int): Int = hsvToArgb((index * GoldenAngle) % 360f, PaletteSaturation, DslMarkerValue)

    private const val GoldenAngle = 137.50776f
    private const val PaletteSaturation = 0.6f
    private const val DslMarkerSaturation = 0.45f
    private const val DslMarkerValue = 0.88f

    private fun hsvToArgb(hue: Float, saturation: Float, value: Float): Int {
        val sector = (hue / 60f).toInt() % 6
        val fraction = hue / 60f - (hue / 60f).toInt()
        val p = value * (1f - saturation)
        val q = value * (1f - saturation * fraction)
        val t = value * (1f - saturation * (1f - fraction))
        val (red, green, blue) = when (sector) {
            0 -> Triple(value, t, p)
            1 -> Triple(q, value, p)
            2 -> Triple(p, value, t)
            3 -> Triple(p, q, value)
            4 -> Triple(t, p, value)
            else -> Triple(value, p, q)
        }
        fun channel(component: Float) = (component.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        return (0xFF shl 24) or (channel(red) shl 16) or (channel(green) shl 8) or channel(blue)
    }
}
