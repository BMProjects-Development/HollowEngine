package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import androidx.compose.runtime.*
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraphNode
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderPinSpec
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.style.UiPaint
import ru.hollowhorizon.hollowengine.client.ui.widgets.ColorPicker
import ru.hollowhorizon.hollowengine.client.ui.widgets.pickerPreview
import ru.hollowhorizon.hollowengine.client.ui.widgets.NumberField
import ru.hollowhorizon.hollowengine.common.utils.Color
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The value of an unlinked input: its name, then a field per component, or for a color a swatch that
 * opens a picker.
 */
@Composable
internal fun ValueFields(
    node: ShaderGraphNode,
    pin: ShaderPinSpec,
    values: List<Float>,
    components: Int,
    actions: ShaderFieldActions,
) {
    val shown = (0 until components).map { values.getOrElse(it) { values.lastOrNull() ?: 0f } }
    fun set(component: Int, value: Float) =
        actions.setValue(node.id, pin.name, shown.toMutableList().also { it[component] = value })

    val label = node.pinLabel(pin.name, false)
    if (components == 1) {
        GraphNumber("gn-field-${node.id}-${pin.name}-0", shown[0], actions, label = label) { set(0, it) }
        return
    }
    Text(label, tags = listOf("gn-pin-label"), modifier = Modifier.size(0.px, UiLength.Auto).grow(1f))
    if (pin.color && components >= 3) {
        ColorSwatch("gn-color-${node.id}-${pin.name}", shown, actions) { actions.setValue(node.id, pin.name, it) }
        return
    }
    Row(tags = listOf("gn-fields"), modifier = Modifier.size(FieldsWidth.px, UiLength.Auto)) {
        shown.forEachIndexed { component, value ->
            GraphNumber("gn-field-${node.id}-${pin.name}-$component", value, actions) { set(component, it) }
        }
    }
}

/** Dragging a number counts as one history step. */
@Composable
internal fun GraphNumber(
    id: String,
    value: Float,
    actions: ShaderFieldActions,
    label: String? = null,
    onChange: (Float) -> Unit,
) {
    NumberField(
        value = value.toDouble(),
        id = id,
        label = label,
        format = { formatValue(it.toFloat()) },
        tags = listOf("gn-field"),
        modifier = Modifier.size(0.px, FieldHeight.px).grow(1f),
        onGestureStart = { actions.beginGesture() },
        onGestureEnd = { actions.endGesture() },
    ) { onChange(rounded(it.toFloat())) }
}

/**
 * A color as a swatch; a press opens a picker, with a field per channel under it for values past 1,
 * such as a bright emission. Everything done while the picker is open is one step back.
 */
@Composable
private fun ColorSwatch(id: String, values: List<Float>, actions: ShaderFieldActions, onChange: (List<Float>) -> Unit) {
    var anchor by remember(id) { mutableStateOf<UiRect?>(null) }
    val color = Color(values[0], values[1], values[2], values.getOrElse(3) { 1f })
    Box(
        id = id,
        tags = listOf("gn-swatch"),
        modifier = Modifier.size(FieldsWidth.px, FieldHeight.px)
            .drawBehind(key = color) {
                val inner = UiRect(bounds.x + 1f, bounds.y + 1f, bounds.width - 2f, bounds.height - 2f)
                drawRect(inner, UiPaint.Color(color.pickerPreview()), radius = 4f)
            }
            .input(hoverable = true, clickable = true).onPress { event ->
                if (event.button == GLFW.GLFW_MOUSE_BUTTON_LEFT && anchor == null) {
                    actions.beginGesture()
                    anchor = UiRect(event.x, event.y, 0f, 0f)
                }
                event.consume()
            },
    )
    val open = anchor ?: return
    DisposableEffect(id, open) {
        onDispose { if (anchor != null) actions.endGesture() }
    }
    Popup(
        anchorBounds = open,
        id = "$id-popup",
        tags = listOf("gn-color-popup"),
        onDismiss = {
            anchor = null
            actions.endGesture()
        },
    ) {
        Column(tags = listOf("gn-color-popup-body")) {
            ColorPicker(
                value = color,
                id = "$id-picker",
                showChannels = true,
                showAlpha = values.size == 4,
                onValueChange = { picked ->
                    onChange(
                        listOf(picked.r, picked.g, picked.b, picked.a).take(values.size).map(::rounded)
                    )
                },
            )
        }
    }
}

internal fun formatValue(value: Float): String =
    if (value == value.toInt().toFloat()) value.toInt().toString() else "%.3f".format(Locale.ROOT, value).trimEnd('0')

private fun rounded(value: Float): Float = (value * 1000f).roundToInt() / 1000f
