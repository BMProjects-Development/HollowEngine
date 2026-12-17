package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraph
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderTarget
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.render.BLUR_MATERIAL
import ru.hollowhorizon.hollowengine.client.ui.render.GRAYSCALE_MATERIAL
import ru.hollowhorizon.hollowengine.client.ui.render.MASK_MATERIAL
import ru.hollowhorizon.hollowengine.client.ui.render.graphPath
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterEffect
import ru.hollowhorizon.hollowengine.client.ui.style.MaskStop
import ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph.previewStops
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorIconButton
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorIcons
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.UiFilter
import java.util.UUID

internal fun SceneEditorState.shiftFilter(node: SceneObject, id: UUID, direction: Int) {
    val selected = node.component(id) as? UiFilter ?: return
    val filters = node.componentsOfType<UiFilter>().filter { it.backdrop == selected.backdrop }.sortedBy { it.order }.toMutableList()
    val index = filters.indexOfFirst { it.componentId == id }
    if (index < 0 || index + direction !in filters.indices) return
    filters.add(index + direction, filters.removeAt(index))
    prefabDocument.history.transaction {
        for ((order, filter) in filters.withIndex()) {
            if (filter.order == order) continue
            val shown = animations.inspectorSpec(node, filter.componentId, filter) as UiFilter
            ui.edits.change(node, filter.componentId, shown.edited { this.order = order })
        }
    }
}

private fun defaultMask() = UiFilterEffect.LinearMask(90f, listOf(MaskStop(0f, 0f), MaskStop(1f, 1f)))

/** Blur needs two passes and the mask needs a generated sampler. Keep their typed authoring controls. */
private fun preset(path: String): UiFilterEffect = when (path) {
    GRAYSCALE_MATERIAL -> UiFilterEffect.Grayscale(1f)
    BLUR_MATERIAL -> UiFilterEffect.Blur(4f)
    MASK_MATERIAL -> defaultMask()
    else -> UiFilterEffect.Shader(path)
}

internal fun UiFilterEffect.resetParameters(): UiFilterEffect =
    if (this is UiFilterEffect.Shader) UiFilterEffect.Shader(name) else preset(graphPath)

internal fun UiFilterEffect.displayName(): String =
    ShaderMaterials.read(graphPath)?.filterLabel?.takeIf(String::isNotBlank)?.lang
        ?: graphPath.substringAfterLast('/').removeSuffix(ShaderGraph.EXTENSION).ifBlank { surfaceText("graph") }

@Composable
private fun FilterSample(effect: UiFilterEffect) {
    Box(modifier = Modifier.size(42.px, 17.px).borderRadius(3f).clip().inputTransparent()) {
        Box(modifier = Modifier.size(100.percent, 100.percent).background(90f, previewStops)
            .filter(effect).inputTransparent()) {
            Text("Aa", modifier = Modifier.align(UiAlign.CENTER, UiAlign.CENTER).fontSize(11f).foreground(UiColor.White).inputTransparent())
        }
    }
}

@Composable
internal fun FilterSection(state: SceneEditorState, node: SceneObject, id: UUID, filter: UiFilter) {
    state.prefabDocument.revision
    fun set(effect: UiFilterEffect) = state.ui.edits.change(node, id, filter.edited {
        this.effect = effect
        if (effect !is UiFilterEffect.Shader) surfaces = emptyMap()
    })
    val value = filter.effect
    var open by remember(id) { mutableStateOf(false) }
    fun choose(path: String) {
        if (path == value.graphPath || (filter.backdrop && path == MASK_MATERIAL)) return
        val next = preset(path)
        set(if (next is UiFilterEffect.Shader && value is UiFilterEffect.Shader) value.copy(name = path) else next)
    }
    val choices = if (!open) emptyList() else ShaderMaterials.graphs.entries.asSequence()
        .filter { (path, graph) -> graph.target == ShaderTarget.POST && graph.filterLabel.isNotBlank() &&
            (!filter.backdrop || path != MASK_MATERIAL) }
        .map { preset(it.key) }
        .sortedBy { it.displayName() }
        .map { effect ->
            UiDropdownItem(effect.displayName(), mark = UiMenuParts.radio(value.graphPath == effect.graphPath),
                tail = { FilterSample(effect) }) { choose(effect.graphPath) }
        }.toList()
    Row(tags = listOf("insp-input-row")) {
        UiDropdown("filter-type-$id", value.displayName(), open, { open = it }, choices)
        Box(modifier = Modifier.size(0.px).grow(1f))
        val defaults = value.resetParameters()
        if (defaults != value || filter.surfaces.isNotEmpty()) {
            InspectorIconButton("hollowengine:textures/gui/icons/gizmo_rotate.svg", surfaceText("reset_filter"), "filter-reset-$id") {
                state.ui.edits.change(node, id, filter.edited {
                    effect = defaults
                    surfaces = emptyMap()
                }, null)
            }
        }
    }
    MaterialPicker(id, value.graphPath, filter.backdrop, ::choose)
    when (value) {
        is UiFilterEffect.Grayscale -> NumberField(value.amount.toDouble(), "amount-$id", surfaceText("amount"),
            slider = true, min = 0.0, max = 1.0, step = 0.01) { set(value.copy(amount = it.toFloat())) }
        is UiFilterEffect.Blur -> NumberField(value.radius.toDouble(), "blur-$id", surfaceText("radius"),
            min = 0.0, step = 0.25) {
            set(value.copy(radius = it.toFloat()))
        }
        is UiFilterEffect.LinearMask -> {
            NumberField(value.angle.toDouble(), "angle-$id", surfaceText("rotation"), step = 1.0) { set(value.copy(angle = it.toFloat())) }
            value.stops.forEachIndexed { i, stop ->
                Row(tags = listOf("insp-input-row")) {
                    for (position in listOf(true, false)) {
                        NumberField((if (position) stop.position else stop.alpha).toDouble(), "stop-$id-$i-$position",
                            if (position) surfaceText("stop") else surfaceText("alpha"),
                            min = 0.0, max = 1.0, step = 0.01, modifier = Modifier.size(0.px).grow(1f)) { next ->
                            val updated = if (position) stop.copy(position = next.toFloat()) else stop.copy(alpha = next.toFloat())
                            set(value.copy(stops = value.stops.toMutableList().apply { set(i, updated) }))
                        }
                    }
                    InspectorIconButton(InspectorIcons.REMOVE, surfaceText("remove_stop"), "remove-stop-$id-$i") {
                        set(value.copy(stops = value.stops.toMutableList().apply { removeAt(i) }))
                    }
                }
            }
            if (value.stops.size < UiFilterEffect.LinearMask.MAX_STOPS) {
                InspectorIconButton(InspectorIcons.ADD, surfaceText("add_stop"), "add-stop-$id") {
                    set(value.copy(stops = (value.stops + MaskStop(0.5f, 0.5f)).sortedBy { it.position }))
                }
            }
        }
        is UiFilterEffect.Shader -> MaterialFields(state, node, id, value, "effect", filter, ::set)
    }
}
