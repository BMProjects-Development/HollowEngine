package ru.hollowhorizon.hollowengine.client.ui.inspector

import androidx.compose.runtime.*
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.ColorPicker
import ru.hollowhorizon.hollowengine.client.ui.widgets.checkerboard
import ru.hollowhorizon.hollowengine.client.ui.widgets.pickerPreview
import ru.hollowhorizon.hollowengine.client.ui.widgets.tooltipOnHover
import ru.hollowhorizon.hollowengine.common.utils.Color

internal object InspectorColorField : InspectorWidget {
    @Composable
    override fun Content(field: InspectorWidgetField) {
        val format = ComponentJson.format
        val color = remember(field.value, format) {
            runCatching { format.decodeFromJsonElement(Color.serializer(), field.value) }.getOrNull()
        } ?: return UnsupportedField(field.label, field.descriptor)
        InspectorColorSwatch("insp-color${field.path}", field.label, color.toUi(), field.description, showChannels = true) { next ->
            if (next != null) field.onChange(format.encodeToJsonElement(Color.serializer(), next.toColor()))
        }
    }
}

@Composable
internal fun InspectorColorSwatch(
    id: String,
    label: String?,
    color: UiColor?,
    description: String? = null,
    showAlpha: Boolean = true,
    clearTooltip: String? = null,
    showChannels: Boolean = false,
    change: (UiColor?) -> Unit,
) {
    var expanded by remember(id) { mutableStateOf(false) }
    Row(tags = listOf("insp-input-row")) {
        if (label != null) Text(label, tags = listOf("insp-label"), modifier = Modifier.size(0.px).grow(1f))
        FieldHelp(description)
        Box(
            id = "$id-chip",
            tags = listOf("insp-color-chip"),
            modifier = Modifier.checkerboard(4f).input(hoverable = true, clickable = true)
                .onClick { event ->
                    if (event.button == GLFW.GLFW_MOUSE_BUTTON_LEFT) expanded = !expanded
                    event.consume()
                }.then(if (label != null) Modifier.tooltipOnHover(label) else Modifier),
        ) {
            if (color != null) Box(modifier = Modifier.size(100.percent, 100.percent).background(color.pickerPreview()).inputTransparent())
        }
        if (clearTooltip != null && color != null) {
            InspectorIconButton(InspectorIcons.REMOVE, clearTooltip, "$id-clear") { change(null) }
        }
    }
    if (expanded) ColorPicker(
        color ?: UiColor.White, change, showAlpha, id = id, modifier = Modifier.size(100.percent), showChannels = showChannels,
    )
}
