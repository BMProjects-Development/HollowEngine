package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraphProperty
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderType
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.CollapsibleSection
import ru.hollowhorizon.hollowengine.client.ui.inspector.Hint
import ru.hollowhorizon.hollowengine.client.ui.inspector.TextRow
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiTextDiagnostic
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiTextInputFilter
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.generated.Lang

@Composable
internal fun PropertyPresentation(index: Int, property: ShaderGraphProperty, change: (ShaderGraphProperty) -> Unit) {
    val id = "gn-property-presentation-$index"
    var expanded by remember(id) { mutableStateOf(false) }
    CollapsibleSection(Lang.Hollowengine.Gui.Shadergraph.Property.PRESENTATION.lang, expanded, id, onToggle = { expanded = !expanded }) {
        TextRow(Lang.Hollowengine.Gui.Shadergraph.Property.GROUP.lang, property.group, "$id-group") { change(property.copy(group = it)) }
        TextRow(Lang.Hollowengine.Gui.Shadergraph.Property.DESCRIPTION.lang, property.description, "$id-description") {
            change(property.copy(description = it))
        }
        if (property.type.isVector && property.type != ShaderType.COLOR) {
            PropertyRange(id, property, change)
        }
    }
}

/** Blank means unbounded. A partly typed interval only reaches the document once it is valid. */
@Composable
private fun PropertyRange(id: String, property: ShaderGraphProperty, change: (ShaderGraphProperty) -> Unit) {
    fun Float?.text() = this?.toString()?.removeSuffix(".0").orEmpty()
    var minimum by remember(id) { mutableStateOf(property.min.text()) }
    var maximum by remember(id) { mutableStateOf(property.max.text()) }
    var step by remember(id) { mutableStateOf(property.step.text()) }
    LaunchedEffect(id, property.min, property.max, property.step) {
        if (minimum.toFloatOrNull() != property.min) minimum = property.min.text()
        if (maximum.toFloatOrNull() != property.max) maximum = property.max.text()
        if (step.toFloatOrNull() != property.step) step = property.step.text()
    }
    fun String.invalid() = isNotEmpty() && toFloatOrNull()?.isFinite() != true
    fun validBounds() = !minimum.invalid() && !maximum.invalid() &&
        (minimum.isEmpty() || maximum.isEmpty() || minimum.toFloat() < maximum.toFloat())
    fun validStep() = step.isEmpty() || !step.invalid() && step.toFloat() > 0f
    fun commit() {
        if (validBounds() && validStep()) change(property.copy(
            min = minimum.toFloatOrNull(), max = maximum.toFloatOrNull(), step = step.toFloatOrNull(),
        ))
    }
    val bounds = validBounds()
    val positive = validStep()
    Row(tags = listOf("insp-input-row")) {
        @Composable
        fun number(key: String, text: String, valid: Boolean, set: (String) -> Unit) {
            val error = if (key == "step") "property.invalid_step" else "property.invalid_range"
            val diagnostics = if (valid) emptyList() else listOf(UiTextDiagnostic(0, text.length, graphText(error)))
            Box(modifier = Modifier.size(0.px).grow(1f)) {
                TextRow(graphText("property.$key"), text, "$id-$key", filter = UiTextInputFilter.DECIMAL,
                    diagnostics = diagnostics) {
                    set(it)
                    commit()
                }
            }
        }
        number("min", minimum, bounds) { minimum = it }
        number("max", maximum, bounds) { maximum = it }
        number("step", step, positive) { step = it }
    }
    when {
        !bounds -> Hint(Lang.Hollowengine.Gui.Shadergraph.Property.INVALID_RANGE.lang)
        !positive -> Hint(Lang.Hollowengine.Gui.Shadergraph.Property.INVALID_STEP.lang)
        else -> Hint(Lang.Hollowengine.Gui.Shadergraph.Property.UNBOUNDED.lang)
    }
}
