package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderTarget
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterPresets
import ru.hollowhorizon.hollowengine.client.ui.style.graphPath
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterEffect
import ru.hollowhorizon.hollowengine.client.ui.style.MaskStop
import ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph.previewStops
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorIconButton
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorIcons
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.UiFilter
import ru.hollowhorizon.hollowengine.common.utils.Color
import java.util.UUID
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

private fun SceneEditorState.stateFilter(node: SceneObject, id: UUID) =
    config(node, id)?.takeIf { it.isType<UiFilter>() && it.complete }

internal fun SceneEditorState.shiftFilter(node: SceneObject, id: UUID, direction: Int) {
    val selected = stateFilter(node, id) ?: return
    val filters = node.components.keys.mapNotNull { key -> stateFilter(node, key)?.let { key to it } }
        .filter { it.second[UiFilter::backdrop] == selected[UiFilter::backdrop] }
        .sortedBy { it.second[UiFilter::order] }.toMutableList()
    val index = filters.indexOfFirst { it.first == id }
    if (index < 0 || index + direction !in filters.indices) return
    filters.add(index + direction, filters.removeAt(index))
    prefabDocument.history.transaction {
        for ((order, item) in filters.withIndex()) {
            val (key, filter) = item
            if (filter[UiFilter::order] == order) continue
            ui.edits.change(node, key, filter.with(UiFilter::order, order))
        }
    }
}

internal fun UiFilterEffect.resetParameters(): UiFilterEffect =
    if (this is UiFilterEffect.Shader) UiFilterEffect.Shader(name) else UiFilterPresets.create(graphPath)

internal fun UiFilterEffect.displayName(): String =
    ShaderMaterials.read(graphPath)?.filterLabel?.takeIf(String::isNotBlank)?.lang
        ?: graphPath.substringAfterLast('/').removeSuffix(ShaderTarget.POST.extension).ifBlank { Lang.Hollowengine.Gui.SceneUi.GRAPH.lang }

@Composable
private fun FilterSample(effect: UiFilterEffect) {
    Box(modifier = Modifier.size(42.px, 17.px).borderRadius(3f).clip().inputTransparent()) {
        Box(modifier = Modifier.size(100.percent, 100.percent).background(90f, previewStops)
            .filter(effect).inputTransparent()) {
            Text("Aa", modifier = Modifier.align(UiAlign.CENTER, UiAlign.CENTER).fontSize(11f).foreground(Color.WHITE).inputTransparent())
        }
    }
}

@Composable
internal fun FilterSection(state: SceneEditorState, node: SceneObject, id: UUID, filter: ComponentConfig) {
    state.prefabDocument.revision
    fun set(effect: UiFilterEffect) {
        val next = filter.with(UiFilter::effect, effect)
        state.ui.edits.change(node, id, if (effect is UiFilterEffect.Shader) next else next.with(UiFilter::surfaces, emptyMap()))
    }
    val value = filter[UiFilter::effect]
    var open by remember(id) { mutableStateOf(false) }
    fun choose(path: String) {
        if (path == value.graphPath || (filter[UiFilter::backdrop] && !UiFilterPresets.supportsBackdrop(path))) return
        val next = UiFilterPresets.create(path)
        set(if (next is UiFilterEffect.Shader && value is UiFilterEffect.Shader) value.copy(name = path) else next)
    }
    val choices = if (!open) emptyList() else ShaderMaterials.graphs.entries.asSequence()
        .filter { (path, graph) -> graph.filterLabel.isNotBlank() && ShaderMaterials.supportsUi(path) &&
            (!filter[UiFilter::backdrop] || UiFilterPresets.supportsBackdrop(path)) }
        .map { UiFilterPresets.create(it.key) }
        .sortedBy { it.displayName() }
        .map { effect ->
            UiDropdownItem(effect.displayName(), mark = UiMenuParts.radio(value.graphPath == effect.graphPath),
                tail = { FilterSample(effect) }) { choose(effect.graphPath) }
        }.toList()
    Row(tags = listOf("insp-input-row")) {
        UiDropdown("filter-type-$id", value.displayName(), open, { open = it }, choices)
        Box(modifier = Modifier.size(0.px).grow(1f))
        val defaults = value.resetParameters()
        if (defaults != value || filter[UiFilter::surfaces].isNotEmpty()) {
            InspectorIconButton(Assets.Hollowengine.Textures.Gui.Icons.GIZMO_ROTATE_ID, Lang.Hollowengine.Gui.SceneUi.RESET_FILTER.lang, "filter-reset-$id") {
                state.ui.edits.change(node, id, filter.with(UiFilter::effect, defaults).with(UiFilter::surfaces, emptyMap()))
            }
        }
    }
    MaterialPicker(id, value.graphPath, filter[UiFilter::backdrop], ::choose)
    when (value) {
        is UiFilterEffect.Grayscale -> NumberField(value.amount.toDouble(), "amount-$id", Lang.Hollowengine.Gui.SceneUi.AMOUNT.lang,
            slider = true, min = 0.0, max = 1.0, step = 0.01) { set(value.copy(amount = it.toFloat())) }
        is UiFilterEffect.Blur -> NumberField(value.radius.toDouble(), "blur-$id", Lang.Hollowengine.Gui.SceneUi.RADIUS.lang,
            min = 0.0, step = 0.25) {
            set(value.copy(radius = it.toFloat()))
        }
        is UiFilterEffect.LinearMask -> MaskGradientFields("fade-$id", value, false, ::set)
        is UiFilterEffect.Shader -> MaterialFields(state, node, id, value, "effect", filter, ::set)
    }
    ApplicationMaskFields(state, node, id, filter[UiFilter::mask]) { mask ->
        state.ui.edits.change(node, id, filter.with(UiFilter::mask, mask))
    }
}

@Composable
internal fun MaskGradientFields(
    id: String, value: UiFilterEffect.LinearMask, radial: Boolean, set: (UiFilterEffect.LinearMask) -> Unit,
) {
    if (!radial) NumberField(value.angle.toDouble(), "angle-$id", Lang.Hollowengine.Gui.SceneUi.ROTATION.lang, step = 1.0) { set(value.copy(angle = it.toFloat())) }
    value.stops.forEachIndexed { i, stop ->
        Row(tags = listOf("insp-input-row")) {
            for (position in listOf(true, false)) {
                NumberField((if (position) stop.position else stop.alpha).toDouble(), "stop-$id-$i-$position",
                    if (position) Lang.Hollowengine.Gui.SceneUi.STOP.lang else Lang.Hollowengine.Gui.SceneUi.ALPHA.lang,
                    min = 0.0, max = 1.0, step = 0.01, modifier = Modifier.size(0.px).grow(1f)) { next ->
                    val updated = if (position) stop.copy(position = next.toFloat()) else stop.copy(alpha = next.toFloat())
                    set(value.copy(stops = value.stops.toMutableList().apply { set(i, updated) }))
                }
            }
            InspectorIconButton(InspectorIcons.REMOVE, Lang.Hollowengine.Gui.SceneUi.REMOVE_STOP.lang, "remove-stop-$id-$i") {
                set(value.copy(stops = value.stops.toMutableList().apply { removeAt(i) }))
            }
        }
    }
    if (value.stops.size < UiFilterEffect.LinearMask.MAX_STOPS) {
        InspectorIconButton(InspectorIcons.ADD, Lang.Hollowengine.Gui.SceneUi.ADD_STOP.lang, "add-stop-$id") {
            set(value.copy(stops = (value.stops + MaskStop(0.5f, 0.5f)).sortedBy { it.position }))
        }
    }
}
