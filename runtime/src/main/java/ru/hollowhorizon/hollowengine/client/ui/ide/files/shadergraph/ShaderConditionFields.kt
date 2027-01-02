package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.Hint
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorIconButton
import ru.hollowhorizon.hollowengine.client.ui.widgets.NumberField
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdown
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

@Composable
internal fun ShaderConditionFields(
    graph: ShaderGraph, index: Int, property: ShaderGraphProperty, change: (ShaderGraphProperty) -> Unit,
) {
    val conditions = property.conditions
    val drivers = graph.properties.filter { graph.usage.canUse(property.name, it.name) }
    if (conditions.isEmpty() && drivers.isEmpty()) return
    val prefix = "gn-condition-$index"
    fun update(next: List<ShaderCondition>) = change(property.copy(conditions = next.distinct()))
    if (graph.usage.invalid(property.name)) Hint(Lang.Hollowengine.Gui.Shadergraph.INVALID_CONDITION.lang)
    conditions.forEachIndexed { row, condition ->
        val id = "$prefix-$row"
        fun replace(next: ShaderCondition) = update(conditions.toMutableList().apply { set(row, next) })
        Row(tags = listOf("insp-input-row")) {
            ConditionPicker("$id-driver", condition.property, "condition-driver") {
                drivers.map { driver ->
                    UiDropdownItem(driver.name) { replace(condition.copy(property = driver.name)) }
                }
            }
            ConditionPicker("$id-operator", condition.operator.symbol, "condition-operator") {
                ShaderComparison.entries.map { op ->
                    UiDropdownItem(op.symbol) { replace(condition.copy(operator = op)) }
                }
            }
            NumberField(condition.value.toDouble(), id = "$id-value", step = 0.01,
                modifier = Modifier.size(0.px).grow(1f)) { value ->
                val threshold = value.toFloat()
                if (threshold.isFinite()) replace(condition.copy(value = threshold))
            }
            InspectorIconButton(Assets.Hollowengine.Textures.Gui.Icons.REMOVE_ID, Lang.Hollowengine.Gui.Shadergraph.REMOVE_CONDITION.lang,
                id = "$id-remove", tags = listOf("insp-inline-icon", "danger")) {
                update(conditions.filterIndexed { i, _ -> i != row })
            }
        }
    }
    if (drivers.isNotEmpty()) {
        ConditionPicker("$prefix-add", Lang.Hollowengine.Gui.Shadergraph.ADD_CONDITION.lang, "condition-add") {
            drivers.map { driver ->
                val options = ShaderComparison.entries.map { op ->
                    val threshold = if (op == ShaderComparison.LESS || op == ShaderComparison.LESS_EQUAL) 1f else 0f
                    val rule = ShaderCondition(driver.name, op, threshold)
                    UiDropdownItem("${driver.name} ${op.symbol} $threshold", enabled = rule !in conditions) {
                        update(conditions + rule)
                    }
                }
                UiDropdownItem(driver.name, children = options)
            }
        }
    }
}

@Composable
private fun ConditionPicker(id: String, text: String, tag: String, choices: () -> List<UiDropdownItem>) {
    var open by remember(id) { mutableStateOf(false) }
    UiDropdown(id, text, open, { open = it }, if (open) choices() else emptyList(), tags = listOf("condition", tag))
}
