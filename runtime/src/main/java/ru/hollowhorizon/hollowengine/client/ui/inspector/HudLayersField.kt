package ru.hollowhorizon.hollowengine.client.ui.inspector

import androidx.compose.runtime.*
import kotlinx.serialization.json.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.ui.UiDefinitionRegistry
import ru.hollowhorizon.hollowengine.common.ui.hud.EngineHudLayers
import ru.hollowhorizon.hollowengine.common.ui.hud.VanillaHudLayers

internal object HudLayersField : InspectorWidget {
    private val known = (EngineHudLayers.all + VanillaHudLayers.all).associateBy { it.toString() }

    @Composable
    override fun Content(field: InspectorWidgetField) {
        val selected = (field.value as? JsonArray).orEmpty().mapTo(linkedSetOf()) { it.jsonPrimitive.content }
        var expanded by remember(field.path) { mutableStateOf(false) }
        CollapsibleSection(
            title = field.label.orEmpty(), expanded = expanded, id = "hud-layers/${field.path}",
            onToggle = { expanded = !expanded },
        ) {
            val ids = known.keys + UiDefinitionRegistry.allOverlays.map { it.id.toString() } + selected
            for (id in ids) key(id) {
                val label = known[id]?.let { "hollowengine.gui.hud_layers.${it.path}".lang } ?: id
                ToggleRow(label, id in selected, help = id) { checked ->
                    val updated = if (checked) selected + id else selected - id
                    field.onChange(JsonArray(updated.map(::JsonPrimitive)))
                }
            }
        }
    }
}
