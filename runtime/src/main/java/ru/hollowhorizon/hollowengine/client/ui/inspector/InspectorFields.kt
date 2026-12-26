package ru.hollowhorizon.hollowengine.client.ui.inspector

import androidx.compose.runtime.*
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.style.UiTextOverflow
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.common.utils.Color

/** A titled group of rows. [boxed] draws the group as a card instead of a ruled heading. */
@Composable
fun Section(title: String, id: String? = null, boxed: Boolean = false, help: String? = null, content: HollowUiContent) {
    Column(id = id, tags = if (boxed) listOf("insp-section", "boxed") else listOf("insp-section")) {
        if (title.isNotEmpty()) {
            if (help == null) Text(title, tags = listOf("insp-section-title"))
            else Row(tags = listOf("insp-field-head")) {
                Text(title, tags = listOf("insp-section-title"), modifier = Modifier.grow(1f))
                FieldHelp(help)
            }
            if (!boxed) Box(tags = listOf("insp-section-rule"))
        }
        Column(tags = listOf("insp-section-body"), content = content)
    }
}

/**
 * A section that folds away, headed by a bar with [icon] so it reads apart from the fields in it.
 * [expanded] stays the caller's state so it survives a rebuild; [trailing] sits at the end of the bar,
 * for the actions that belong to the whole section.
 */
@Composable
fun CollapsibleSection(
    title: String,
    expanded: Boolean,
    id: String? = null,
    icon: String? = null,
    trailing: HollowUiContent? = null,
    iconTint: Color? = null,
    collapsible: Boolean = true,
    onToggle: () -> Unit,
    content: HollowUiContent,
) {
    Column(id = id, tags = listOf("insp-section", "insp-section-fold")) {
        Row(
            id = id?.let { "$it-head" },
            tags = listOf("insp-section-head"),
            attributes = mapOf("expanded" to expanded.toString()),
            modifier = if (!collapsible) Modifier else Modifier.input(hoverable = true, clickable = true).cursor(UiCursorShape.HAND).onClick { event ->
                    if (event.button == GLFW.GLFW_MOUSE_BUTTON_LEFT) onToggle()
                    event.consume()
                },
        ) {
            icon?.let { Image(it, tags = listOf("insp-section-icon"), modifier = iconTint?.let { tint -> Modifier.tint(tint) } ?: Modifier) }
            Text(title, tags = listOf("insp-section-title"))
            trailing?.invoke()
            if (collapsible) DisclosureArrow(expanded)
        }
        if (collapsible && expanded) Column(tags = listOf("insp-section-body"), content = content)
    }
}

@Composable
fun Label(text: String) = Text(text, tags = listOf("insp-label"))

@Composable
fun Hint(text: String) = Text(text, tags = listOf("insp-hint"))

@Composable
fun Readonly(label: String, value: String) {
    Row(tags = listOf("insp-readonly")) {
        Text(label, tags = listOf("insp-readonly-label"))
        Text(value, tags = listOf("insp-readonly-value"), modifier = Modifier.tooltipOnHover(value))
    }
}

@Composable
fun TextRow(
    label: String,
    value: String,
    id: String? = null,
    filter: UiTextInputFilter = UiTextInputFilter.ANY,
    completions: UiCompletionContributor? = null,
    highlighter: UiSyntaxHighlighter? = null,
    diagnostics: List<UiTextDiagnostic> = emptyList(),
    highlightRevision: Long = 0L,
    trailing: HollowUiContent? = null,
    help: String? = null,
    onChange: (String) -> Unit,
) {
    Column(tags = listOf("insp-field")) {
        if (label.isNotEmpty()) FieldLabel(label, help)
        Row(tags = listOf("insp-input-row")) {
            TextField(
                value = value,
                id = id ?: "insp-input-$label",
                filter = filter,
                insight = UiCodeInsight(
                    completions = completions,
                    highlighter = highlighter,
                    diagnostics = diagnostics,
                    highlightRevision = highlightRevision,
                ),
                fontSize = 9f,
                onChange = onChange,
                tags = listOf("insp-input"),
                modifier = Modifier.grow(1f),
            )
            trailing?.invoke()
        }
    }
}

@Composable
fun NameRow(label: String, value: String, id: String? = null, onCommit: (String) -> Unit) {
    var draft by remember(value) { mutableStateOf(value) }
    TextRow(label, draft, id = id) { next ->
        draft = next
        val trimmed = next.trim()
        if (trimmed.isNotEmpty() && trimmed != value) onCommit(trimmed)
    }
}

/** A whole number with its type's bounds and conversion kept at the inspector boundary. */
@Composable
fun NumberRow(
    label: String,
    value: Int,
    id: String? = null,
    min: Int = Int.MIN_VALUE,
    max: Int = Int.MAX_VALUE,
    onChange: (Int) -> Unit,
) = NumberRow(label, value.toDouble(), whole = true, id = id, min = min.toDouble(), max = max.toDouble()) {
    onChange(it.toInt())
}

/** A floating-point number; [slider] uses the supplied bounds as the slider's range. */
@Composable
fun NumberRow(
    label: String,
    value: Float,
    id: String? = null,
    min: Float = -Float.MAX_VALUE,
    max: Float = Float.MAX_VALUE,
    help: String? = null,
    step: Float? = null,
    slider: Boolean = false,
    onChange: (Float) -> Unit,
) = NumberRow(
    label, value.toDouble(), whole = false, id = id, min = min.toDouble(), max = max.toDouble(),
    help = help, step = step?.toDouble(), slider = slider,
) { onChange(it.toFloat()) }

/** `Label:  ‹ value ›`, a number of an inspector with its label in front; [help] is the label's tooltip. */
@Composable
fun NumberRow(
    label: String,
    value: Double,
    whole: Boolean = false,
    id: String? = null,
    min: Double = -Double.MAX_VALUE,
    max: Double = Double.MAX_VALUE,
    help: String? = null,
    slider: Boolean = false,
    step: Double? = null,
    onGestureEnd: () -> Unit = {},
    onChange: (Double) -> Unit,
) {
    Row(tags = listOf("insp-number-row")) {
        if (label.isNotEmpty()) Text(
            label,
            tags = if (help != null) listOf("insp-number-label", "hinted") else listOf("insp-number-label"),
            modifier = Modifier.textWrap(false).textOverflow(UiTextOverflow.DOTS)
                .then(if (help != null) Modifier.tooltipOnHover(help) else Modifier),
        )
        NumberField(
            value = value,
            id = "insp-number${id ?: "-$label"}",
            whole = whole,
            min = min,
            max = max,
            slider = slider,
            step = step,
            modifier = Modifier.size(0.px, UiLength.Fit).grow(1f),
            onGestureEnd = onGestureEnd,
            onChange = onChange,
        )
    }
}

@Composable
fun ToggleRow(
    label: String,
    checked: Boolean,
    switch: Boolean = false,
    hint: String? = null,
    help: String? = null,
    onChange: (Boolean) -> Unit,
) {
    Row(
        tags = listOf("insp-check-row"),
        modifier = Modifier.input(hoverable = true, clickable = true).cursor(UiCursorShape.HAND).onClick { event ->
            if (event.button == GLFW.GLFW_MOUSE_BUTTON_LEFT) onChange(!checked)
            event.consume()
        }.let { if (hint != null) it.tooltipOnHover(hint) else it },
    ) {
        if (switch) {
            Text(label, tags = listOf("insp-check-label"))
            FieldHelp(help)
            Checkbox(checked = checked, variant = UiCheckboxVariant.SWITCH, onCheckedChange = onChange)
        } else {
            Checkbox(checked = checked, tags = listOf("insp-checkbox"), onCheckedChange = onChange)
            Text(label, tags = listOf("insp-check-label"))
            FieldHelp(help)
        }
    }
}

@Composable
fun PillFlow(id: String? = null, content: HollowUiContent) {
    Layout(
        content = content,
        id = id,
        tags = listOf("insp-pill-flow"),
        modifier = Modifier.size(100.percent, UiLength.Fit).lineSpacing(3f).textWrap(),
        measurePolicy = UiMeasurePolicies.InlineFlow,
    )
}

@Composable
fun Pill(label: String, active: Boolean, id: String? = null, onClick: () -> Unit) {
    InlineWidget(
        id = id ?: "insp-pill-$label",
        tags = if (active) listOf("insp-pill", "active") else listOf("insp-pill"),
        modifier = Modifier.input(hoverable = true, clickable = true).cursor(UiCursorShape.HAND).onClick { event ->
                if (event.button == GLFW.GLFW_MOUSE_BUTTON_LEFT) onClick()
                event.consume()
            },
    ) {
        Text(label, tags = listOf("insp-pill-label"))
    }
}

@Composable
fun <T> Pills(values: List<T>, current: T, label: (T) -> String, onChange: (T) -> Unit) {
    PillFlow {
        values.forEach { value ->
            Pill(label(value), value == current) { onChange(value) }
        }
    }
}

@Composable
fun InspectorButton(
    label: String,
    icon: String? = null,
    id: String? = null,
    modifier: Modifier = Modifier,
    tags: List<String> = emptyList(),
    onClick: () -> Unit,
) = Button(label, id = id, icon = icon, tags = listOf("insp-button") + tags, modifier = modifier, onClick = onClick)

@Composable
fun InspectorIconButton(
    icon: String,
    tooltip: String,
    id: String? = null,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    tags: List<String> = emptyList(),
    onClick: () -> Unit,
) = IconButton(
    icon,
    tooltip,
    id = id,
    active = active,
    tags = listOf("inline", "insp-icon-button") + tags,
    modifier = modifier,
    onClick = onClick,
)

@Composable
fun DisclosureArrow(expanded: Boolean) {
    Box(
        tags = listOf("insp-arrow"),
        attributes = mapOf("expanded" to if (expanded) "true" else "false"),
    )
}
