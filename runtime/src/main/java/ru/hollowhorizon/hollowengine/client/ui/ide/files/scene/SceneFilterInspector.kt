package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderTarget
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.IdeInspectorHost
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.*
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterEffect
import ru.hollowhorizon.hollowengine.client.ui.style.MaskStop
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorIconButton
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorIcons
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxShaderDeclaration
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxShaderDeclarations
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.UiFilter
import java.util.UUID

internal fun SceneEditorState.shiftFilter(node: SceneObject, id: UUID, direction: Int) {
    val filters = node.componentsOfType<UiFilter>().sortedBy { it.order }.toMutableList()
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

internal fun UiFilterEffect.Shader.aligned(declaration: VfxShaderDeclaration): UiFilterEffect.Shader {
    val scalars = declaration.uniforms.filter { it.count == 1 }
    val arrays = declaration.uniforms.filter { it.count > 1 }
    return copy(
        arguments = scalars.associate { it.name to (arguments[it.name] ?: it.defaults.firstOrNull() ?: 0f) },
        vectors = arrays.associate { uniform ->
            uniform.name to (vectors[uniform.name]?.takeIf { it.size == uniform.count }
                ?: List(uniform.count) { uniform.defaults.getOrNull(it) ?: 0f })
        },
        textures = declaration.samplers.associateWith { textures[it] ?: declaration.samplerDefaults[it].orEmpty() },
    )
}

@Composable
internal fun FilterSection(state: SceneEditorState, node: SceneObject, id: UUID, filter: UiFilter) {
    state.prefabDocument.revision
    val filters = node.componentsOfType<UiFilter>().sortedBy { it.order }
    val index = filters.indexOfFirst { it.componentId == id }
    fun set(effect: UiFilterEffect) = state.ui.edits.change(node, id, filter.edited { this.effect = effect })
    val kind = when (filter.effect) {
        is UiFilterEffect.Grayscale -> "gray"
        is UiFilterEffect.Blur -> "blur"
        is UiFilterEffect.LinearMask -> "mask"
        is UiFilterEffect.Shader -> "graph"
    }
    var open by remember(id) { mutableStateOf(false) }
    Row(tags = listOf("insp-input-row")) {
        UiDropdown("filter-type-$id", surfaceText(kind), open, { open = it }, listOf(
            UiDropdownItem(surfaceText("gray")) { if (kind != "gray") set(UiFilterEffect.Grayscale(1f)) },
            UiDropdownItem(surfaceText("blur")) { if (kind != "blur") set(UiFilterEffect.Blur(1f)) },
            UiDropdownItem(surfaceText("mask")) {
                if (kind != "mask") set(UiFilterEffect.LinearMask(0f, listOf(MaskStop(0f, 0f), MaskStop(1f, 1f))))
            },
            UiDropdownItem(surfaceText("graph")) { if (kind != "graph") set(UiFilterEffect.Shader("")) },
        ))
        Box(modifier = Modifier.size(0.px).grow(1f))
        if (filters.size > 1) {
            IconButton("hollowengine:textures/gui/icons/up.svg", vfxText("move_up"), "filter-up-$id",
                enabled = index > 0, iconSize = 11f) { state.shiftFilter(node, id, -1) }
            IconButton("hollowengine:textures/gui/icons/down.svg", vfxText("move_down"), "filter-down-$id",
                enabled = index < filters.lastIndex, iconSize = 11f) { state.shiftFilter(node, id, 1) }
        }
        InspectorIconButton("hollowengine:textures/gui/icons/gizmo_rotate.svg", surfaceText("reset_filter"), "filter-reset-$id") {
            set(UiFilterEffect.Grayscale(0f))
        }
    }
    when (val value = filter.effect) {
        is UiFilterEffect.Grayscale -> NumberField(value.amount.toDouble(), "amount-$id", surfaceText("amount"),
            slider = true, min = 0.0, max = 1.0, step = 0.01,
            onGestureStart = state::beginGesture, onGestureEnd = state::endGesture) { set(value.copy(amount = it.toFloat())) }
        is UiFilterEffect.Blur -> NumberField(value.radius.toDouble(), "blur-$id", surfaceText("radius"),
            min = 0.0, step = 0.25, onGestureStart = state::beginGesture, onGestureEnd = state::endGesture) {
            set(value.copy(radius = it.toFloat()))
        }
        is UiFilterEffect.LinearMask -> {
            NumberField(value.angle.toDouble(), "angle-$id", surfaceText("rotation"), step = 1.0,
                onGestureStart = state::beginGesture, onGestureEnd = state::endGesture) { set(value.copy(angle = it.toFloat())) }
            value.stops.forEachIndexed { i, stop ->
                Row(tags = listOf("insp-input-row")) {
                    for (position in listOf(true, false)) {
                        NumberField((if (position) stop.position else stop.alpha).toDouble(), "stop-$id-$i-$position",
                            if (position) surfaceText("stop") else surfaceText("alpha"),
                            min = 0.0, max = 1.0, step = 0.01, modifier = Modifier.size(0.px).grow(1f),
                            onGestureStart = state::beginGesture, onGestureEnd = state::endGesture) { next ->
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
        is UiFilterEffect.Shader -> Unit
    }
    val effect = filter.effect as? UiFilterEffect.Shader ?: return
    VfxAssetRow(surfaceText("graph"), effect.name, id = "filter-graph-$id",
        candidates = { VfxShaderAssets.list(ShaderTarget.POST).filter { VfxShaderDeclarations.of(it)?.target == ShaderTarget.POST } },
        exists = { VfxShaderDeclarations.of(it)?.target == ShaderTarget.POST },
    ) { name ->
        val shader = UiFilterEffect.Shader(name)
        val declaration = VfxShaderDeclarations.of(name)?.takeIf { it.target == ShaderTarget.POST }
        set(if (declaration == null) shader else shader.aligned(declaration))
    }
    surfaceHint(surfaceText("graph_pending"))
    if (effect.name.isBlank()) return
    val declaration = VfxShaderDeclarations.of(effect.name)?.takeIf { it.target == ShaderTarget.POST }
    Button(surfaceText("open"), "filter-open-$id", enabled = declaration != null) { IdeInspectorHost.openAsset(effect.name) }
    if (declaration == null) {
        surfaceHint(surfaceText("missing_graph"))
        return
    }
    val aligned = effect.aligned(declaration)
    val path = PrefabOpEditor.relativePath(state.root, node)
    val stale = state.animations.document?.animation?.properties.orEmpty().filter {
        it.componentId == id && it.target?.path.orEmpty() == path &&
            it.property.startsWith("effect.") && ComponentFields.read(filter, it.property) == null
    }
    if (stale.isNotEmpty()) surfaceHint(surfaceText("stale") + " " + stale.joinToString { it.property })
    if (aligned != effect) {
        surfaceHint(surfaceText("changed"))
        Button(surfaceText("align"), "filter-align-$id") { set(aligned) }
        return
    }
    for (uniform in declaration.uniforms) {
        val key = uniform.name
        val vector = effect.vectors[key]
        val values = vector ?: listOf(effect.arguments.getValue(key))
        surfaceHint(key)
        for ((channel, value) in values.withIndex()) {
            val field = if (vector == null) "effect.arguments.$key"
            else "effect.vectors.${ComponentFields.mapSegment(key, vector)}.$channel"
            NumberField(value.toDouble(), "filter-$id-$field", step = 0.01,
                onGestureStart = {
                    state.animations.focusField(node, id, field)
                    state.beginGesture()
                },
                onGestureEnd = state::endGesture,
            ) {
                val next = it.toFloat()
                if (vector == null) set(effect.copy(arguments = effect.arguments + (key to next)))
                else set(effect.copy(vectors = effect.vectors + (key to vector.toMutableList().apply { set(channel, next) })))
            }
        }
    }
    for ((name, value) in effect.textures) {
        VfxAssetRow(name, value, VfxTextureExtensions, id = "filter-$id-$name") {
            set(effect.copy(textures = effect.textures + (name to it)))
        }
    }
}
