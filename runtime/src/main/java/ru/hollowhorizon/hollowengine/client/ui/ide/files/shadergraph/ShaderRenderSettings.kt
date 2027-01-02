package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.models.MaterialBlend
import ru.hollowhorizon.hollowengine.common.models.MaterialState
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

private fun stateLabel(key: String) = "hollowengine.gui.material_ref.$key".lang

@Composable
internal fun ReadOnlyRenderSettings(state: MaterialState) {
    if (state == MaterialState()) return
    Section(Lang.Hollowengine.Gui.MaterialRef.STATE.lang) {
        state.blend?.let { Readonly(Lang.Hollowengine.Gui.MaterialRef.BLEND.lang, graphText("render.${it.name.lowercase()}")) }
        for ((key, flag) in listOf(
            "cull" to state.cull, "depth_test" to state.depthTest,
            "depth_write" to state.depthWrite, "cast_shadow" to state.castShadow,
        )) {
            if (flag != null) Readonly(stateLabel(key), graphText(if (flag) "render.yes" else "render.no"))
        }
        state.alphaCutoff?.let { Readonly(Lang.Hollowengine.Gui.MaterialRef.ALPHA_CUTOFF.lang, formatValue(it)) }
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
        Lang.Hollowengine.Gui.MaterialRef.STATE.lang, expanded, id, onToggle = { expanded = !expanded },
        trailing = {
            if (count > 0) Text(count.toString(), tags = listOf("material-state-count"),
                modifier = Modifier.tooltipOnHover(Lang.Hollowengine.Gui.MaterialRef.STATE_COUNT.lang))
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
        if (count > 0) InspectorButton(Lang.Hollowengine.Gui.MaterialRef.RESET_STATE.lang, id = "$id-reset") { update(MaterialState()) }
    }
}

@Composable
internal fun MaterialAlphaCutoff(id: String, threshold: Float?, inherited: Float?, update: (Float?) -> Unit) {
    Row(tags = listOf("insp-input-row")) {
        if (threshold == null) {
            StateLabel("alpha_cutoff")
            InspectorButton(Lang.Hollowengine.Gui.MaterialRef.OVERRIDE.lang, id = "$id-cutoff-enable", tags = listOf("material-state-edit")) {
                update(inherited ?: 0.1f)
            }
        } else {
            MaterialNumberField(threshold, "$id-alpha-cutoff", Lang.Hollowengine.Gui.MaterialRef.ALPHA_CUTOFF.lang, min = 0f, max = 1f,
                modifier = Modifier.size(0.px).grow(1f)) { update(it) }
            MaterialReset("$id-cutoff-reset") { update(null) }
        }
    }
}

@Composable
internal fun MaterialReset(id: String, reset: () -> Unit) {
    InspectorIconButton(Assets.Hollowengine.Textures.Gui.Icons.UNDO_ID, Lang.Hollowengine.Gui.MaterialRef.RESET.lang, id,
        tags = listOf("insp-inline-icon"), onClick = reset)
}

@Composable
internal fun MaterialParameterMenu(id: String, choices: MutableList<UiDropdownItem>.() -> Unit) {
    var open by remember(id) { mutableStateOf(false) }
    val title = Lang.Hollowengine.Gui.MaterialRef.ADD_PARAMETER.lang
    val items = if (open) buildList(choices) else emptyList()
    UiDropdown(id, title, open, { open = it }, items,
        icon = Assets.Hollowengine.Textures.Gui.Icons.ADD_ID, tags = listOf("material-add"), search = title)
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
    val inherit = Lang.Hollowengine.Gui.Shadergraph.Render.INHERIT.lang
    val options = if (!open) emptyList() else buildList {
        add(UiDropdownItem(inherit, mark = UiMenuParts.radio(current == null)) { change(null) })
        for (value in values) add(UiDropdownItem(label(value), mark = UiMenuParts.radio(current == value)) { change(value) })
    }
    Row(tags = listOf("insp-input-row")) {
        StateLabel(key)
        UiDropdown(id, current?.let(label) ?: inherit, open, { open = it }, options, tags = listOf("material-state-picker"))
    }
}
