package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.models.MaterialBlend
import ru.hollowhorizon.hollowengine.common.models.MaterialState

private fun stateLabel(key: String) = "hollowengine.gui.material_ref.$key".lang

@Composable
internal fun ReadOnlyRenderSettings(state: MaterialState) {
    if (state == MaterialState()) return
    Section(stateLabel("state")) {
        state.blend?.let { Readonly(stateLabel("blend"), graphText("render.${it.name.lowercase()}")) }
        for ((key, flag) in listOf(
            "cull" to state.cull, "depth_test" to state.depthTest,
            "depth_write" to state.depthWrite, "cast_shadow" to state.castShadow,
        )) {
            if (flag != null) Readonly(stateLabel(key), graphText(if (flag) "render.yes" else "render.no"))
        }
        state.alphaCutoff?.let { Readonly(stateLabel("alpha_cutoff"), formatValue(it)) }
    }
}

/** Absent values keep following the material graph or the original mesh. */
@Composable
internal fun ShaderRenderSettings(
    id: String, state: MaterialState, inheritedCutoff: Float? = null,
    sampled: MaterialState? = null, statePath: String? = null, shadows: Boolean = true, update: (MaterialState) -> Unit,
) {
    var expanded by remember(id) { mutableStateOf(false) }
    val count = listOf(state.blend, state.cull, state.depthTest, state.depthWrite, state.castShadow, state.alphaCutoff)
        .count { it != null }
    CollapsibleSection(
        stateLabel("state"), expanded, id, onToggle = { expanded = !expanded },
        trailing = {
            if (count > 0) Text(count.toString(), tags = listOf("material-state-count"),
                modifier = Modifier.tooltipOnHover(stateLabel("state_count")))
        },
    ) {
        val shown = sampled ?: state
        val animated = if (statePath == null) null else LocalAnimatedFields.current
        @Composable
        fun field(name: String, editor: @Composable () -> Unit) {
            if (statePath == null) editor() else AnimatedField(animated, "$statePath.$name", editor = editor)
        }
        field(MaterialState::blend.name) {
            StateChoice("$id-blend", "blend", shown.blend, MaterialBlend.entries, { graphText("render.${it.name.lowercase()}") }) {
                update(state.copy(blend = it))
            }
        }
        field(MaterialState::cull.name) {
            StateFlag(id, "cull", shown.cull) { update(state.copy(cull = it)) }
        }
        field(MaterialState::depthTest.name) {
            StateFlag(id, "depth_test", shown.depthTest) { update(state.copy(depthTest = it)) }
        }
        field(MaterialState::depthWrite.name) {
            StateFlag(id, "depth_write", shown.depthWrite) { update(state.copy(depthWrite = it)) }
        }
        if (shadows) field(MaterialState::castShadow.name) {
            StateFlag(id, "cast_shadow", shown.castShadow) { update(state.copy(castShadow = it)) }
        }
        field(MaterialState::alphaCutoff.name) {
            MaterialAlphaCutoff(id, shown.alphaCutoff, inheritedCutoff) { update(state.copy(alphaCutoff = it)) }
        }
        if (count > 0) InspectorButton(stateLabel("reset_state"), id = "$id-reset") { update(MaterialState()) }
    }
}

@Composable
internal fun MaterialAlphaCutoff(id: String, threshold: Float?, inherited: Float?, update: (Float?) -> Unit) {
    Row(tags = listOf("insp-input-row")) {
        if (threshold == null) {
            StateLabel("alpha_cutoff")
            InspectorButton(stateLabel("override"), id = "$id-cutoff-enable", tags = listOf("material-state-edit")) {
                update(inherited ?: 0.1f)
            }
        } else {
            MaterialNumberField(threshold, "$id-alpha-cutoff", stateLabel("alpha_cutoff"), min = 0f, max = 1f,
                modifier = Modifier.size(0.px).grow(1f)) { update(it) }
            MaterialReset("$id-cutoff-reset") { update(null) }
        }
    }
}

@Composable
internal fun MaterialReset(id: String, reset: () -> Unit) {
    InspectorIconButton("hollowengine:textures/gui/icons/undo.svg", stateLabel("reset"), id,
        tags = listOf("insp-inline-icon"), onClick = reset)
}

@Composable
internal fun MaterialParameterMenu(id: String, choices: MutableList<UiDropdownItem>.() -> Unit) {
    var open by remember(id) { mutableStateOf(false) }
    val title = stateLabel("add_parameter")
    val items = if (open) buildList(choices) else emptyList()
    UiDropdown(id, title, open, { open = it }, items,
        icon = "hollowengine:textures/gui/icons/add.svg", tags = listOf("material-add"), search = title)
}

@Composable
private fun StateLabel(key: String) {
    val label = stateLabel(key)
    Text(label, tags = listOf("material-state-label"), modifier = Modifier.tooltipOnHover(label))
}

@Composable
private fun StateFlag(id: String, key: String, current: Boolean?, change: (Boolean?) -> Unit) {
    StateChoice("$id-$key", key, current, listOf(true, false),
        { graphText(if (it) "render.yes" else "render.no") }, change)
}

@Composable
private fun <T : Any> StateChoice(
    id: String, key: String, current: T?, values: List<T>, label: (T) -> String, change: (T?) -> Unit,
) {
    var open by remember(id) { mutableStateOf(false) }
    val inherit = graphText("render.inherit")
    val options = if (!open) emptyList() else buildList {
        add(UiDropdownItem(inherit, mark = UiMenuParts.radio(current == null)) { change(null) })
        for (value in values) add(UiDropdownItem(label(value), mark = UiMenuParts.radio(current == value)) { change(value) })
    }
    Row(tags = listOf("insp-input-row")) {
        StateLabel(key)
        UiDropdown(id, current?.let(label) ?: inherit, open, { open = it }, options, tags = listOf("material-state-picker"))
    }
}
