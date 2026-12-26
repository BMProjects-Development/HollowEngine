package ru.hollowhorizon.hollowengine.client.ui.widgets

import androidx.compose.runtime.*
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.history.UndoHistory
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.style.UiGradientStop
import java.util.UUID
import kotlin.math.floor

/** How wide a [ColorPicker] is, for whatever is laid out under it to match. */
const val ColorPickerWidth = 180f

/** HSV uses a unit preview. The selected RGB scale stays fixed while dragging through darker HDR values. */
@Composable
fun ColorPicker(
    value: UiColor,
    onValueChange: (UiColor) -> Unit,
    showAlpha: Boolean = true,
    id: String? = null,
    tags: Iterable<String> = emptyList(),
    modifier: Modifier? = null,
    showChannels: Boolean = false,
) {
    val pickerId = id ?: remember { "color-picker-${UUID.randomUUID()}" }
    var selected by remember(id) { mutableStateOf(value.toHsv()) }
    val hsv = if (selected.toUiColor() == value) selected else value.toHsv(selected.hue)

    fun update(next: HsvColor) {
        selected = next
        onValueChange(next.toUiColor())
    }

    fun editChannel(next: UiColor) {
        selected = next.toHsv(hsv.hue)
        onValueChange(next)
    }

    fun editAlpha(alpha: Float) {
        selected = hsv.copy(alpha = alpha)
        onValueChange(value.copy(alpha = alpha))
    }

    Column(
        id = id,
        tags = tags + "color-picker",
        modifier = Modifier.size(ColorPickerWidth.px, UiLength.Fit).gap(4.px).then(modifier ?: Modifier),
    ) {
        Box(
            tags = listOf("color-picker-saturation-value"),
            modifier = Modifier.size(100.percent, 112.px)
                .background(HsvColor(hsv.hue, 1f, 1f, 1f).toUiColor())
                .border(1.px, PickerBorderColor, 3f)
                .borderRadius(3f)
                .clip(true),
        ) {
            Box(
                modifier = Modifier.size(100.percent, 100.percent).background(
                    90f,
                    listOf(
                        UiGradientStop(0f, UiColor.White),
                        UiGradientStop(1f, UiColor(1f, 1f, 1f, 0f)),
                    ),
                ),
            )
            Box(
                modifier = Modifier.size(100.percent, 100.percent).background(
                    180f,
                    listOf(
                        UiGradientStop(0f, UiColor(0f, 0f, 0f, 0f)),
                        UiGradientStop(1f, UiColor.Black),
                    ),
                ),
            )
            Box(
                tags = listOf("color-picker-cursor"),
                modifier = Modifier.size(10.px, 10.px)
                    .position((hsv.saturation * 100f).percent - 5.px, ((1f - hsv.value) * 100f).percent - 5.px)
                    .background(hsv.preview().copy(alpha = 1f))
                    .border(2.px, UiColor.White, 5f)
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
                    .background(UiColor.White)
                    .border(1.px, UiColor.Black, 2f)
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
                        .border(1.px, UiColor(0.65f, 0.68f, 0.74f, 1f), 3f)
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
                    val opaque = preview.copy(alpha = 1f)
                    Box(
                        modifier = Modifier.size(100.percent, 100.percent).background(
                            90f,
                            listOf(
                                UiGradientStop(0f, opaque.copy(alpha = 0f)),
                                UiGradientStop(1f, opaque),
                            ),
                        ),
                    )
                    Box(
                        tags = listOf("color-picker-alpha-cursor"),
                        modifier = Modifier.size(6.px, 16.px)
                            .position((hsv.alpha.coerceIn(0f, 1f) * 100f).percent - 3.px, (-1).px)
                            .background(UiColor.White)
                            .border(1.px, UiColor.Black, 2f)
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
                NumberField(value.red.toDouble(), "$pickerId-r", "R", min = 0.0, modifier = cell) {
                    editChannel(value.copy(red = it.toFloat()))
                }
                NumberField(value.green.toDouble(), "$pickerId-g", "G", min = 0.0, modifier = cell) {
                    editChannel(value.copy(green = it.toFloat()))
                }
                NumberField(value.blue.toDouble(), "$pickerId-b", "B", min = 0.0, modifier = cell) {
                    editChannel(value.copy(blue = it.toFloat()))
                }
                if (showAlpha) NumberField(value.alpha.toDouble(), "$pickerId-a", "A", min = 0.0, max = 1.0, modifier = cell) {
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
    fun preview(): UiColor = toUiColor(1f)

    fun toUiColor(multiplier: Float = scale): UiColor {
        val scaledHue = hue * 6f
        val sector = floor(scaledHue).toInt()
        val fraction = scaledHue - floor(scaledHue)
        val v = value * multiplier
        val p = v * (1f - saturation)
        val q = v * (1f - saturation * fraction)
        val t = v * (1f - saturation * (1f - fraction))
        val (red, green, blue) = when (sector % 6) {
            0 -> Triple(v, t, p)
            1 -> Triple(q, v, p)
            2 -> Triple(p, v, t)
            3 -> Triple(p, q, v)
            4 -> Triple(t, p, v)
            else -> Triple(v, p, q)
        }
        return UiColor(red, green, blue, alpha)
    }
}

private fun UiColor.toHsv(fallbackHue: Float = 0f): HsvColor {
    val color = pickerPreview()
    val maximum = maxOf(color.red, color.green, color.blue)
    val minimum = minOf(color.red, color.green, color.blue)
    val delta = maximum - minimum
    val hue = when {
        delta == 0f -> fallbackHue
        maximum == color.red -> ((color.green - color.blue) / delta).mod(6f) / 6f
        maximum == color.green -> ((color.blue - color.red) / delta + 2f) / 6f
        else -> ((color.red - color.green) / delta + 4f) / 6f
    }
    return HsvColor(hue, if (maximum == 0f) 0f else delta / maximum, maximum, alpha, rgbScale)
}

private val UiColor.rgbScale: Float get() = maxOf(red, green, blue).coerceAtLeast(1f)

internal fun UiColor.pickerPreview(): UiColor {
    val scale = rgbScale
    return UiColor(red.coerceAtLeast(0f) / scale, green.coerceAtLeast(0f) / scale, blue.coerceAtLeast(0f) / scale, alpha)
}

private val HueStops = listOf(
    UiGradientStop(0f, UiColor(1f, 0f, 0f)),
    UiGradientStop(1f / 6f, UiColor(1f, 1f, 0f)),
    UiGradientStop(2f / 6f, UiColor(0f, 1f, 0f)),
    UiGradientStop(3f / 6f, UiColor(0f, 1f, 1f)),
    UiGradientStop(4f / 6f, UiColor(0f, 0f, 1f)),
    UiGradientStop(5f / 6f, UiColor(1f, 0f, 1f)),
    UiGradientStop(1f, UiColor(1f, 0f, 0f)),
)

private val PickerBorderColor = UiColor(0.42f, 0.45f, 0.51f, 1f)
