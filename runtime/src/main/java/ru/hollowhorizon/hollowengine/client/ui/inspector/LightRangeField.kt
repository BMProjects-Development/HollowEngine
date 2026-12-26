@file:OptIn(ExperimentalSerializationApi::class)

package ru.hollowhorizon.hollowengine.client.ui.inspector

import androidx.compose.runtime.*
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.ComponentConfig
import ru.hollowhorizon.hollowengine.common.scene.LightSource

private const val RANGE_LANG = "hollowengine.component.hollowengine.light.range"

/** A detached document may have only the explicit range of a light saved before modes were introduced. */
internal class LightRangeEdit(private val config: ComponentConfig) {
    private val range = config.type.schema.property(LightSource::range.name)
    private val mode = config.type.schema.property(LightSource::autoRange.name)
    val overridden = mode in config || range in config
    val automatic = when {
        mode in config -> config[LightSource::autoRange]
        range in config && config[range] != null -> false
        else -> config[mode] as? Boolean ?: true
    }
    val calculated = LightSource.automaticRange(
        config[LightSource::intensity.name] as? Float ?: LightSource.DEFAULT_INTENSITY,
    )
    val manual = config[range] as? Float ?: calculated

    fun select(auto: Boolean): ComponentConfig {
        if (auto == automatic) return config
        val next = config.with(LightSource::autoRange, auto)
        return if (!auto && config[range] == null) next.with(LightSource::range, calculated) else next
    }

    fun reset(): ComponentConfig = config.reset(mode).reset(range)
}

internal object LightRangeField : InspectorComponentWidget {
    override val siblings = setOf(LightSource::range.name)

    override fun accepts(config: ComponentConfig) = config.isType<LightSource>()

    @Composable
    override fun Content(field: InspectorWidgetField) {
        val automatic = (field.value as? JsonPrimitive)?.booleanOrNull ?: true
        Row(tags = listOf("insp-number-row")) {
            Text(field.label.orEmpty(), tags = listOf("insp-number-label"))
            RangeMode(field.path, automatic, compact = false) { field.onChange(JsonPrimitive(it)) }
        }
    }

    @Composable
    override fun Content(field: InspectorComponentField) = field.RangeRow()
}

@Composable
private fun InspectorComponentField.RangeRow() {
    val path = "$componentPath/${LightSource::range.name}"
    val edit = LightRangeEdit(config)
    val history = LocalNumberFieldHistory.current
    val hint = if (edit.automatic) {
        "$RANGE_LANG.automatic_hint".lang(formatUiNumber(edit.calculated.toDouble(), false))
    } else "$RANGE_LANG.manual_hint".lang

    fun commit(next: ComponentConfig) {
        if (next === config) return
        if (history == null) onChange(next) else history.transaction { onChange(next) }
    }

    Row(tags = listOf("insp-number-row")) {
        Text(label, tags = listOf("insp-number-label", "hinted"), modifier = Modifier.tooltipOnHover(hint))
        if (!edit.automatic) {
            Box(modifier = Modifier.size(0.px, UiLength.Fit).grow(1f)) {
                AnimatedField(animated, LightSource::range.name) {
                    val descriptor = config.type.codec.descriptor
                    val index = descriptor.getElementIndex(LightSource::range.name)
                    val hints = fieldHints(config.type.id, descriptor, index)
                    AutoNumberField(null, null, PrimitiveKind.FLOAT, hints, edit.manual.toDouble(), path) { next ->
                        onChange(config.with(LightSource::range, next.toFloat()))
                    }
                }
            }
        }
        RangeMode(path, edit.automatic, compact = !edit.automatic) { commit(edit.select(it)) }
        if (allowReset && edit.overridden) {
            InspectorIconButton(InspectorIcons.REMOVE, "hollowengine.gui.inspector.reset_value".lang, id = "$path-reset") {
                commit(edit.reset())
            }
        }
    }
}

@Composable
private fun RangeMode(path: String, auto: Boolean, compact: Boolean, onSelect: (Boolean) -> Unit) {
    var expanded by remember(path) { mutableStateOf(false) }
    val automatic = "$RANGE_LANG.automatic".lang
    val manual = "$RANGE_LANG.manual".lang
    UiDropdown(
        id = "insp-range-mode$path",
        label = if (compact) "" else if (auto) automatic else manual,
        expanded = expanded,
        onExpandedChange = { expanded = it },
        items = listOf(
            UiDropdownItem(automatic, mark = UiMenuParts.radio(auto)) { onSelect(true) },
            UiDropdownItem(manual, mark = UiMenuParts.radio(!auto)) { onSelect(false) },
        ),
        tags = if (compact) listOf("insp-range") else listOf("insp-range", "expanded-label"),
    )
}
