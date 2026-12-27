package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import androidx.compose.runtime.Composable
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

/** Unset fields follow the settings of the primitive, particle or ribbon using this graph. */
@Composable
internal fun ShaderRenderSettings(id: String, state: MaterialState, update: (MaterialState) -> Unit) {
    Section(stateLabel("state")) {
        Label(stateLabel("blend"))
        PillFlow {
            Pill(graphText("render.inherit"), state.blend == null, "$id-blend-default") { update(state.copy(blend = null)) }
            for (mode in MaterialBlend.entries) {
                Pill(graphText("render.${mode.name.lowercase()}"), state.blend == mode, "$id-blend-$mode") {
                    update(state.copy(blend = mode))
                }
            }
        }
        StateFlag(id, "cull", state.cull) { update(state.copy(cull = it)) }
        StateFlag(id, "depth_test", state.depthTest) { update(state.copy(depthTest = it)) }
        StateFlag(id, "depth_write", state.depthWrite) { update(state.copy(depthWrite = it)) }
        StateFlag(id, "cast_shadow", state.castShadow) { update(state.copy(castShadow = it)) }
        ToggleRow(stateLabel("alpha_cutoff"), state.alphaCutoff != null) {
            update(state.copy(alphaCutoff = if (it) 0.1f else null))
        }
        state.alphaCutoff?.let { threshold ->
            NumberRow("", threshold, id = "$id-alpha-cutoff", min = 0f, max = 1f, slider = true) {
                update(state.copy(alphaCutoff = it))
            }
        }
    }
}

@Composable
private fun StateFlag(id: String, key: String, current: Boolean?, change: (Boolean?) -> Unit) {
    Label(stateLabel(key))
    PillFlow {
        Pill(graphText("render.inherit"), current == null, "$id-$key-default") { change(null) }
        Pill(graphText("render.yes"), current == true, "$id-$key-yes") { change(true) }
        Pill(graphText("render.no"), current == false, "$id-$key-no") { change(false) }
    }
}
