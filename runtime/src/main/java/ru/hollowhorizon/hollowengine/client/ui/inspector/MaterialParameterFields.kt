package ru.hollowhorizon.hollowengine.client.ui.inspector

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraph
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraphProperty
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderType
import ru.hollowhorizon.hollowengine.client.shadergraph.defaults
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.entity.LocalEntityEditorSession
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph.MaterialReset
import ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph.graphText
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.*
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterEffect.Shader
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.utils.Color

internal val ShaderGraphProperty.title get() = label.ifBlank { name }.lang

private fun Shader.parameterSegment(key: String) =
    ComponentFields.mapSegment(key, arguments[key] ?: vectors[key] ?: colors[key] ?: textures[key] ?: source(key))

internal fun Shader.parameterPath(prefix: String, property: ShaderGraphProperty): String {
    val key = property.name
    val part = when {
        property.type == ShaderType.TEXTURE -> "textures"
        key in colors -> "colors"
        key in vectors -> "vectors"
        else -> "arguments"
    }
    val field = "$part.${parameterSegment(key) ?: key}"
    return if (prefix.isEmpty()) field else "$prefix.$field"
}

/** A track names the original storage (including vector width), even when a graph accepts both colors and vectors. */
internal fun Shader.resetParameter(property: ShaderGraphProperty, keyed: Boolean): Shader {
    val name = property.name
    if (!keyed) return withoutParameter(name)
    val values = property.defaults()
    return when {
        name in vectors -> copy(vectors = vectors + (name to values))
        name in colors -> copy(colors = colors + (name to Color(values[0], values[1], values[2], values.getOrElse(3) { 1f })))
        else -> withParameter(property)
    }
}

internal fun staleMaterialTracks(
    source: Any, effect: Shader, prefix: String, tracks: List<String>, invalid: Set<String>,
) = tracks.filter {
    val field = it.removePrefix("$prefix.")
    (ComponentFields.read(source, field) == null && ComponentFields.readDiscrete(source, field) == null) ||
        (!field.startsWith("state.") && invalid.any { name -> field.substringAfter('.').substringBefore('.') == effect.parameterSegment(name) })
}

@Composable
internal fun StaleMaterialTracks(effect: Shader, prefix: String, tracks: List<String>, invalid: Set<String>, source: Any = effect) {
    val stale = staleMaterialTracks(source, effect, prefix, tracks, invalid)
    if (stale.isNotEmpty()) Hint(surfaceText("stale") + " " + stale.joinToString())
}

/** Inherited values are displayed immediately. Only an explicit edit materializes an override. */
@Composable
internal fun MaterialParameterRow(
    id: String, graph: ShaderGraph, property: ShaderGraphProperty, effect: Shader, sampled: Shader,
    prefix: String, tracks: List<String>, active: Boolean, set: (Shader) -> Unit,
    reset: (() -> Unit)?, texture: (@Composable (String, String) -> Unit)? = null, disabledHint: String? = null,
) {
    val key = property.name
    val label = property.title
    val value = if (effect.overridesParameter(key)) effect else effect.withParameter(property)
    val path = value.parameterPath(prefix, property)
    val tracked = tracks.firstOrNull { it == path || it.startsWith("$path.") }
    val focus = LocalVfxFieldFocus.current
    val driven = LocalVfxDriven.current
    val hint = listOfNotNull(
        disabledHint,
        property.description.takeIf { it.isNotBlank() }?.lang,
        property.conditions.takeIf { it.isNotEmpty() }?.joinToString(" ${graphText("condition_and")} ") { condition ->
            val driver = graph.property(condition.property)?.title ?: condition.property
            val threshold = condition.value.toString().removeSuffix(".0")
            "$driver ${condition.operator.symbol} $threshold"
        },
    ).joinToString("\n")
    if (property.type == ShaderType.TEXTURE && texture == null) {
        val reference = sampled.textures[key] ?: value.textures[key].orEmpty()
        Text(label, tags = listOf("insp-label"), modifier = Modifier.tooltipOnHover(reference.ifBlank { key }))
    }
    val outer = if (hint.isEmpty()) Modifier else Modifier.tooltipOnHover(hint)
    Row(modifier = outer, tags = listOf("material-property")) {
        Column(
            id = "material-property-$id-$key", modifier = if (active) Modifier else PassiveSubtree,
            tags = if (active) listOf("material-fields") else listOf("material-fields", "inactive"),
        ) {
            when {
                key in effect.bindings -> Readonly(label, "hollowengine.gui.material_ref.binding".lang)
                property.type == ShaderType.TEXTURE -> if (texture != null) {
                    texture(label, path)
                } else AnimatedField(LocalAnimatedFields.current, path) {
                    val reference = sampled.textures[key] ?: value.textures[key].orEmpty()
                    AssetPathField(reference, label, "material-$id-$key", { it.assets(VfxTextureExtensions) },
                        exists = textureValidator(reference, presets = true),
                        placeholder = "hollowengine.gui.material_ref.no_texture".lang,
                        previewTexture = true,
                    ) { next -> set(effect.copy(textures = effect.textures + (key to next))) }
                }
                key in value.colors -> {
                    val shown = sampled.colors[key] ?: value.colors.getValue(key)
                    AnimatedField(LocalAnimatedFields.current, path, driverDefaults = "RGBA",
                        prepareDriver = if (effect.overridesParameter(key)) null else ({ set(value) })) {
                        InspectorColorSwatch("material-$id-$key", label, shown, showAlpha = property.type.width == 4,
                            showChannels = true) { next ->
                            if (next != null) {
                                val driver = driven(path)
                                if (driver != null) driver.writeColor(shown, next)
                                else set(effect.copy(colors = effect.colors + (key to next)))
                            }
                        }
                    }
                }
                else -> ParameterNumbers(id, property, path, value, sampled, set, effect.overridesParameter(key))
            }
        }
        if (tracked != null) IconButton("hollowengine:textures/gui/icons/timeline/filter.svg", label, "track-$id-$key") {
            focus(tracked)
        }
        if (reset != null) MaterialReset("material-reset-$id-$key", reset)
        else if (active && !effect.overridesParameter(key)) InspectorIconButton(InspectorIcons.ADD, "hollowengine.gui.material_ref.override".lang,
            "material-override-$id-$key", tags = listOf("insp-inline-icon")) { set(value) }
        else Box(tags = listOf("material-icon-space"))
    }
}

@Composable
private fun ParameterNumbers(
    id: String, property: ShaderGraphProperty, path: String, value: Shader, sampled: Shader, set: (Shader) -> Unit,
    overridden: Boolean,
) {
    val key = property.name
    val vector = value.vectors[key]
    val values = if (vector == null) listOfNotNull(sampled.arguments[key] ?: value.arguments[key])
        else sampled.vectors[key]?.takeIf { it.size == vector.size } ?: vector
    val driven = LocalVfxDriven.current
    val focus = LocalVfxFieldFocus.current
    fun write(next: Map<Int, Float>) {
        val changed = vector?.toMutableList()
        for ((channel, number) in next) {
            val field = if (vector == null) path else "$path.$channel"
            val driver = driven(field)
            when {
                driver?.drives(0) == true -> driver.write(mapOf(0 to number))
                changed != null -> changed[channel] = number
                else -> set(value.copy(arguments = value.arguments + (key to number)))
            }
        }
        if (changed != null && changed != vector) set(value.copy(vectors = value.vectors + (key to changed)))
    }
    if (vector != null && property.type == ShaderType.COLOR && values.size in 3..4) {
        val color = Color(values[0], values[1], values[2], values.getOrElse(3) { 1f })
        InspectorColorSwatch("vector-$id-$key", property.title, color, showAlpha = values.size == 4) { next ->
            if (next != null) {
                val channels = listOf(next.r, next.g, next.b, next.a)
                write(values.indices.filter { channels[it] != values[it] }.associateWith { channels[it] })
            }
        }
    } else if (vector != null) Label(property.title)
    for (channels in values.indices.chunked(2)) Row(tags = listOf("insp-input-row")) {
        for (channel in channels) Box(modifier = Modifier.size(0.px).grow(1f)) {
            val field = if (vector == null) path else "$path.$channel"
            AnimatedField(LocalAnimatedFields.current, field, driverDefaults = "",
                prepareDriver = if (overridden) null else ({ set(value) })) {
                MaterialNumberField(
                    values[channel], "material-$id-$field", if (vector == null) property.title else "XYZW"[channel].toString(),
                    property.min, property.max, property.step, focus = { focus(field) },
                ) { write(mapOf(channel to it)) }
            }
        }
    }
}

/** NumberField owns the drag preview and history. Remote edits publish once, before the gesture commits. */
@Composable
internal fun MaterialNumberField(
    value: Float, id: String, label: String, min: Float?, max: Float?, step: Float? = null,
    modifier: Modifier = Modifier, remote: Boolean = LocalEntityEditorSession.current != null,
    focus: () -> Unit = {}, write: (Float) -> Unit,
) {
    val pending = remember(id) { arrayOfNulls<Float>(1) }
    val commit by rememberUpdatedState(write)
    NumberField(
        value.toDouble(), id, label,
        min = min?.toDouble() ?: Double.NEGATIVE_INFINITY,
        max = max?.toDouble() ?: Double.POSITIVE_INFINITY,
        step = step?.toDouble() ?: 0.01,
        slider = min != null && max != null,
        modifier = modifier,
        onGestureStart = focus,
        onGestureEnd = {
            val last = pending[0]
            pending[0] = null
            if (last != null && last != value) commit(last)
        },
    ) { next ->
        if (remote) pending[0] = next.toFloat() else commit(next.toFloat())
    }
}
