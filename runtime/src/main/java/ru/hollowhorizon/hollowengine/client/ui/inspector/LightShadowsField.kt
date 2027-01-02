@file:OptIn(ExperimentalSerializationApi::class)

package ru.hollowhorizon.hollowengine.client.ui.inspector

import androidx.compose.runtime.*
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.PrimitiveKind
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

internal object LightShadowsField : InspectorComponentWidget {
    override val siblings = emptySet<String>()
    private val serializer = LightShadows.serializer()
    private val descriptor = serializer.descriptor
    private val enabled = LightShadows::enabled.name
    private val range = LightShadows::range.name
    private val interval = LightShadows::updateInterval.name
    private val custom = setOf(enabled, range, interval)
    private val modeRows = listOf(range, interval).map(descriptor::getElementIndex)

    override fun accepts(config: ComponentConfig) = config.isType<LightSource>()

    override fun matches(value: Any, query: String) = matchesInspectorFields(null, descriptor, value, query)

    @Composable
    override fun Content(field: InspectorComponentField) {
        val config = field.config
        val property = config.type.schema.property(field.name)
        val value = config[property] as? LightShadows ?: LightShadows()
        val lightRange = LightRangeEdit(config).effective
        val reset: (() -> Unit)? = if (field.allowReset && property in config) {
            { field.onChange(config.reset(property)) }
        } else null
        Settings("${field.componentPath}/${field.name}", value, lightRange, field.query, reset) {
            field.onChange(config.with(LightSource::shadows, it))
        }
    }

    @Composable
    override fun Content(field: InspectorWidgetField) {
        val format = ComponentJson.format
        val value = remember(field.value, format) {
            runCatching { format.decodeFromJsonElement(serializer, field.value) }.getOrNull()
        } ?: return UnsupportedField(field.label, field.descriptor)
        Settings(field.path, value, null, field.query, null) {
            field.onChange(format.encodeToJsonElement(serializer, it))
        }
    }

    @Composable
    private fun Settings(
        path: String, value: LightShadows, lightRange: Float?, query: String, reset: (() -> Unit)?,
        change: (LightShadows) -> Unit,
    ) {
        var open by remember(path) { mutableStateOf(value.enabled) }
        val animated = LocalAnimatedFields.current
        CollapsibleSection(
            LIGHT_SHADOWS_LANG.lang, open || query.isNotBlank(), path, icon = Assets.Hollowengine.Textures.Gui.Icons.SHADOW_ID,
            trailing = {
                if (reset != null) InspectorIconButton(
                    InspectorIcons.REMOVE, Lang.Hollowengine.Gui.Inspector.RESET_VALUE.lang, "$path-reset", onClick = reset,
                )
                Box(tags = listOf("insp-shadow-switch"), attributes = mapOf("keyed" to (animated?.isAnimated(enabled) != null).toString())) {
                    AnimatedField(animated, enabled) {
                        Checkbox(
                            checked = value.enabled, variant = UiCheckboxVariant.SWITCH, id = "$path/$enabled",
                            modifier = Modifier.input(hoverable = true, clickable = true).tooltipOnHover("$LIGHT_SHADOWS_LANG.enabled".lang),
                            onCheckedChange = {
                                open = it
                                change(value.copy(enabled = it))
                            },
                        )
                    }
                }
            },
            onToggle = { open = !open },
        ) {
            AutoFields(null, descriptor, value, path, query, excluded = custom, onChange = change)
            FieldRows(null, descriptor, value, null, query, emptySet(), indices = modeRows) { index, name, label, hints ->
                val distance = name == range
                val number = if (distance) value.range?.toDouble() else value.updateInterval?.toDouble()
                val kind = if (distance) PrimitiveKind.FLOAT else PrimitiveKind.INT
                val id = "$path/$name"
                val hint = if (distance && lightRange != null) {
                    "$LIGHT_SHADOWS_LANG.range_limit".lang(formatUiNumber(lightRange.toDouble(), false))
                } else ComponentLabels.fieldDescription(descriptor, index)
                fun edit(next: Double?) = change(
                    if (distance) value.copy(range = next?.toFloat()) else value.copy(updateInterval = next?.toInt())
                )
                LightNumberModeRow(id, label, hint, number == null, onSelect = { auto ->
                    if (auto != (number == null)) {
                        val initial = if (distance) lightRange ?: LightSource.automaticRange(LightSource.DEFAULT_INTENSITY) else 1f
                        edit(if (auto) null else initial.toDouble())
                    }
                }) {
                    if (number != null) AutoNumberField(null, null, kind, hints, number, id) { edit(it) }
                }
            }
        }
    }
}
