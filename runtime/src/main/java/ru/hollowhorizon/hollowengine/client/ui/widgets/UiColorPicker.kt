package ru.hollowhorizon.hollowengine.client.ui.widgets

import androidx.compose.runtime.*
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.history.UndoHistory
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.style.UiGradientStop
import ru.hollowhorizon.hollowengine.common.utils.Color
import java.util.UUID

/** How wide a [ColorPicker] is, for whatever is laid out under it to match. */
const val ColorPickerWidth = 180f

/** HSV uses a unit preview. The selected RGB scale stays fixed while dragging through darker HDR values. */
@Composable
fun ColorPicker(
    value: Color,
    onValueChange: (Color) -> Unit,
    showAlpha: Boolean = true,
    id: String? = null,
    tags: Iterable<String> = emptyList(),
    modifier: Modifier? = null,
    showChannels: Boolean = false,
) {
    val pickerId = id ?: remember { "color-picker-${UUID.randomUUID()}" }
    var selected by remember(id) { mutableStateOf(value.toPickerHsv()) }
    val hsv = if (selected.toColor() == value) selected else value.toPickerHsv(selected.hue)

    fun update(next: HsvColor) {
        selected = next
        onValueChange(next.toColor())
    }

    fun editChannel(next: Color) {
        selected = next.toPickerHsv(hsv.hue)
        onValueChange(next)
    }

    fun editAlpha(alpha: Float) {
        selected = hsv.copy(alpha = alpha)
        onValueChange(value.copy(a = alpha))
    }

    Column(
        id = id,
        tags = tags + "color-picker",
        modifier = Modifier.size(ColorPickerWidth.px, UiLength.Fit).gap(4.px).then(modifier ?: Modifier),
    ) {
        Box(
            tags = listOf("color-picker-saturation-value"),
            modifier = Modifier.size(100.percent, 112.px)
                .background(HsvColor(hsv.hue, 1f, 1f, 1f).toColor())
                .border(1.px, PickerBorderColor, 3f)
                .borderRadius(3f)
                .clip(true),
        ) {
            Box(
                modifier = Modifier.size(100.percent, 100.percent).background(
                    90f,
                    listOf(
                        UiGradientStop(0f, Color.WHITE),
                        UiGradientStop(1f, Color(1f, 1f, 1f, 0f)),
                    ),
                ),
            )
            Box(
                modifier = Modifier.size(100.percent, 100.percent).background(
                    180f,
                    listOf(
                        UiGradientStop(0f, Color.TRANSPARENT),
                        UiGradientStop(1f, Color.BLACK),
                    ),
                ),
            )
            Box(
                tags = listOf("color-picker-cursor"),
                modifier = Modifier.size(10.px, 10.px)
                    .position((hsv.saturation * 100f).percent - 5.px, ((1f - hsv.value) * 100f).percent - 5.px)
                    .background(hsv.preview().copy(a = 1f))
                    .border(2.px, Color.WHITE, 5f)
                    .borderRadius(5f),
            )
            PickerInputLayer("$pickerId-sv", UiCursorShape.CROSSHAIR) { event ->
                updateSaturationValue(event, hsv, ::update)
            }
        }

        Box(
            tags = listOf("color-picker-hue"),
            modifier = Modifier.size(100.percent, 14.px)
                .background(90f, HueStops)
                .border(1.px, PickerBorderColor, 3f)
                .borderRadius(3f),
        ) {
            Box(
                tags = listOf("color-picker-hue-cursor"),
                modifier = Modifier.size(6.px, 16.px)
                    .position((hsv.hue * 100f).percent - 3.px, (-1).px)
                    .background(Color.WHITE)
                    .border(1.px, Color.BLACK, 2f)
                    .borderRadius(2f),
            )
            PickerInputLayer("$pickerId-hue", UiCursorShape.HAND) { event -> updateHue(event, hsv, ::update) }
        }

        if (showAlpha) {
            val preview = value.pickerPreview()
            Row(modifier = Modifier.size(100.percent, 20.px).alignItems(vertical = UiAlign.CENTER)) {
                Box(
                    tags = listOf("color-picker-preview"),
                    modifier = Modifier.size(18.px, 18.px)
                        .checkerboard(4f)
                        .border(1.px, Color(0.65f, 0.68f, 0.74f, 1f), 3f)
                        .borderRadius(3f)
                        .clip(true),
                ) {
                    Box(modifier = Modifier.size(100.percent, 100.percent).background(preview))
                }
                Box(
                    tags = listOf("color-picker-alpha"),
                    modifier = Modifier.size(0.px, 14.px).grow(1f)
                        .margin(6.px, 0.px, 0.px, 0.px)
                        .checkerboard(4f)
                        .border(1.px, PickerBorderColor, 3f)
                        .borderRadius(3f),
                ) {
                    val opaque = preview.copy(a = 1f)
                    Box(
                        modifier = Modifier.size(100.percent, 100.percent).background(
                            90f,
                            listOf(
                                UiGradientStop(0f, opaque.copy(a = 0f)),
                                UiGradientStop(1f, opaque),
                            ),
                        ),
                    )
                    Box(
                        tags = listOf("color-picker-alpha-cursor"),
                        modifier = Modifier.size(6.px, 16.px)
                            .position((hsv.alpha.coerceIn(0f, 1f) * 100f).percent - 3.px, (-1).px)
                            .background(Color.WHITE)
                            .border(1.px, Color.BLACK, 2f)
                            .borderRadius(2f),
                    )
                    PickerInputLayer("$pickerId-alpha", UiCursorShape.HAND) { event ->
                        editAlpha((event.localX / event.width.coerceAtLeast(1f)).coerceIn(0f, 1f))
                    }
                }
            }
        }
        if (showChannels) {
            Row(modifier = Modifier.size(100.percent).gap(3.px)) {
                val cell = Modifier.size(0.px, UiLength.Fit).grow(1f)
                NumberField(value.r.toDouble(), "$pickerId-r", "R", min = 0.0, modifier = cell) {
                    editChannel(value.copy(r = it.toFloat()))
                }
                NumberField(value.g.toDouble(), "$pickerId-g", "G", min = 0.0, modifier = cell) {
                    editChannel(value.copy(g = it.toFloat()))
                }
                NumberField(value.b.toDouble(), "$pickerId-b", "B", min = 0.0, modifier = cell) {
                    editChannel(value.copy(b = it.toFloat()))
                }
                if (showAlpha) NumberField(value.a.toDouble(), "$pickerId-a", "A", min = 0.0, max = 1.0, modifier = cell) {
                    editAlpha(it.toFloat())
                }
            }
        }
    }
}

@Composable
private fun PickerInputLayer(id: String, cursor: UiCursorShape, update: (UiEvent) -> Unit) {
    val history = LocalNumberFieldHistory.current
    val gesture = remember(id, history) { PickerGesture(history) }
    DisposableEffect(gesture) { onDispose { gesture.finish() } }
    Box(
        id = id,
        modifier = Modifier.size(100.percent, 100.percent).cursor(cursor).input(hoverable = true, draggable = true)
            .onPress { event ->
                if (event.button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return@onPress
                gesture.begin()
                update(event)
                event.consume()
            }
            .onDrag { event ->
                if (!gesture.active) return@onDrag
                update(event)
                event.consume()
            }.onRelease { event ->
                if (event.button != GLFW.GLFW_MOUSE_BUTTON_LEFT || !gesture.active) return@onRelease
                gesture.finish()
                event.consume()
            },
    )
}

private class PickerGesture(private val history: UndoHistory?) {
    var active = false
        private set

    fun begin() {
        finish()
        active = true
        history?.begin()
    }

    fun finish() {
        if (!active) return
        active = false
        history?.commit()
    }
}

private fun updateSaturationValue(event: UiEvent, current: HsvColor, update: (HsvColor) -> Unit) {
    update(
        current.copy(
            saturation = (event.localX / event.width.coerceAtLeast(1f)).coerceIn(0f, 1f),
            value = (1f - event.localY / event.height.coerceAtLeast(1f)).coerceIn(0f, 1f),
        ),
    )
}

private fun updateHue(event: UiEvent, current: HsvColor, update: (HsvColor) -> Unit) {
    update(current.copy(hue = (event.localX / event.width.coerceAtLeast(1f)).coerceIn(0f, 1f)))
}

private data class HsvColor(
    val hue: Float,
    val saturation: Float,
    val value: Float,
    val alpha: Float,
    val scale: Float = 1f,
) {
    fun preview(): Color = toColor(1f)

    fun toColor(multiplier: Float = scale): Color =
        Color.Hsv(hue * 360f, saturation, value * multiplier).toSrgb(a = alpha).snapshot()
}

private fun Color.toPickerHsv(fallbackHue: Float = 0f): HsvColor {
    val hsv = pickerPreview().toHsv(minChroma = 0f)
    val hue = if (hsv.s == 0f) fallbackHue else hsv.h / 360f
    return HsvColor(hue, hsv.s, hsv.v, a, rgbScale)
}

private val Color.rgbScale: Float get() = maxOf(r, g, b).coerceAtLeast(1f)

internal fun Color.pickerPreview(): Color {
    val scale = rgbScale
    return Color(r.coerceAtLeast(0f) / scale, g.coerceAtLeast(0f) / scale, b.coerceAtLeast(0f) / scale, a)
}

private val HueStops = listOf(
    UiGradientStop(0f, Color.RED),
    UiGradientStop(1f / 6f, Color.YELLOW),
    UiGradientStop(2f / 6f, Color.GREEN),
    UiGradientStop(3f / 6f, Color.CYAN),
    UiGradientStop(4f / 6f, Color.BLUE),
    UiGradientStop(5f / 6f, Color.MAGENTA),
    UiGradientStop(1f, Color.RED),
)

private val PickerBorderColor = Color(0.42f, 0.45f, 0.51f, 1f)
