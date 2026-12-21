package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.AnimationComponentKey
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.style.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSize
import ru.hollowhorizon.hollowengine.common.ui.scene.UiBorder
import java.util.UUID
import ru.hollowhorizon.hollowengine.client.render.DebugLines
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanel
import ru.hollowhorizon.hollowengine.common.utils.math.*

internal fun DebugLines.Batch.surfaceGuides(node: SceneObject) {
    val owner = UiHierarchy.surfaceOf(node) ?: node
    for (panel in owner.componentsOfType<UiPanel>()) {
        val size = panel.resolveSurface()?.resolution?.takeIf { it.valid() } ?: continue
        val w = panel.width / 2f
        val h = size.panelHeight(panel.width) / 2f
        fun point(x: Float, y: Float, z: Float) = owner.worldTransform.transform(Vec3f(x, y, z), 1f, MutableVec3f())
        val center = point(0f, 0f, 0f)
        val color = 0xff47c4fa.toInt()
        val corners = listOf(point(-w, -h, 0f), point(w, -h, 0f), point(w, h, 0f), point(-w, h, 0f))
        for (i in corners.indices) line(corners[i], corners[(i + 1) % 4], color)
        val tip = point(0f, 0f, w)
        line(center, tip, color)
        for (sign in listOf(-1f, 1f)) line(tip, point(sign * w * 0.1f, 0f, w * 0.8f), color)
    }
}

@Composable
internal fun surfaceHint(text: String) = Text(text, tags = listOf("insp-hint"))

@Composable
internal fun SceneComponentMenu(state: SceneEditorState, node: SceneObject) {
    val owner = if (node === state.root && state.prefabDocument.prefab.ownerType == PrefabOwner.SCENE) node.scene else node
    val ui = node.isUiNode()
    val widget = node.componentOfType<UiWidget>(true)
    val key = "components-${node.address}"
    var expanded by remember(key) { mutableStateOf(false) }
    val entries = if (expanded) buildList {
        val existing = if (owner is Scene) owner.components.entries.toList() else visibleTreeComponents(node, node === state.root)
        for ((id, spec) in existing) {
            add(UiDropdownItem(componentLabel(spec), mark = UiMenuParts.icon(componentIcon(spec))) {
                state.selectComponent(owner.ownerAddress, id)
            })
        }
        val choices = sceneComponentChoices(owner, false).filterNot {
            widget is UiBox && it is UiGap || !ui && it is UiWidget
        }
        val additions = componentItems(choices, enabled = !state.prefabDocument.readOnly) { spec ->
            val id = UUID.randomUUID()
            if (node.isRemoved) return@componentItems
            when (spec) {
                is UiFilter -> {
                    spec.effect = UiFilterEffect.Grayscale(1f)
                    spec.backdrop = true
                    spec.order = node.componentsOfType<UiFilter>().size
                }
                is UiBoxShadow -> SceneStyleModifiers.write(spec, UiProps.Shadows, listOf(defaultShadow))
                is UiTextEffects -> SceneStyleModifiers.write(spec, UiProps.TextEffects, emptyList())
            }
            val encoded = SceneComponentData.encode(spec, true) ?: return@componentItems
            if (state.prefabDocument.edit(SceneEdit.Component(owner.ownerAddress, id, null, encoded))) {
                state.selectComponent(owner.ownerAddress, id)
            }
        }
        additions.forEachIndexed { index, item ->
            add(if (index == 0 && existing.isNotEmpty()) item.copy(separatorBefore = true) else item)
        }
    } else emptyList()
    UiDropdown(key, surfaceText("components"), expanded,
        { expanded = it }, entries, icon = PartIcons.ADD)
}

@Composable
internal fun SurfaceNodeSection(state: SceneEditorState, node: SceneObject) {
    state.prefabDocument.revision
    val widget = node.componentOfType<UiWidget>(true)
    val selected = state.selectedComponent
    val hasGap = node.componentOfType<UiGap>(true) != null
    val components = node.components.entries.filter { (_, spec) ->
        spec.isUiComponent() && spec !is UiBox && !(hasGap && spec.isFlowWidget())
    }
    fun rank(spec: Any) = when (spec) {
        is UiWidget, is UiSurface, is UiGap -> 0
        is UiSize -> 1
        is UiFilter -> 3
        else -> 2
    }
    val ordered = components.sortedWith(compareBy({ rank(it.value) }, { (it.value as? UiFilter)?.backdrop == false },
        { (it.value as? UiFilter)?.order ?: 0 }))
    val chains = ordered.mapNotNull { it.value as? UiFilter }.groupBy { it.backdrop }
    if (widget != null) {
        WidgetLayout(state, node)
        state.ui.current?.layouts?.get(node.address)?.anchor?.issue?.let { surfaceHint(surfaceText(it.name.lowercase())) }
    }
    for ((id, spec) in ordered) key(node, id) {
        val chain = (spec as? UiFilter)?.let { chains[it.backdrop] }.orEmpty()
        val index = chain.indexOfFirst { it.componentId == id }
        val title = if (spec is UiFilter) {
            val label = surfaceText(if (spec.backdrop) "backdrop_chain" else "content_chain")
            val number = if (chain.size > 1) " ${index + 1}" else ""
            "[$label$number]: ${spec.effect.displayName()}"
        } else componentLabel(spec)
        var expanded by remember { mutableStateOf(rank(spec) == 0 || selected == id || spec is UiTextStyle) }
        LaunchedEffect(selected) { if (selected == id) expanded = true }
        val modifier = spec is UiWidgetModifier
        val primary = spec is UiWidget
        val session = state.animations.session?.takeIf { state.animations.document?.readOnly == false }
        val animKey = AnimationComponentKey(PrefabOpEditor.relativePath(state.root, node), id)
        val enabled = node.componentEnabled(id)
        CollapsibleSection(
            title = if (spec is UiSize) surfaceText("constraints") else title,
            expanded = expanded, id = "component-$id", icon = componentIcon(spec),
            iconTint = when (spec) {
                is UiPadding -> paddingTint
                is UiMargin -> marginTint
                is UiBorder -> borderTint
                else -> null
            },
            collapsible = spec !is UiInputTransparent,
            trailing = {
                if (index >= 0 && chain.size > 1) {
                    if (index > 0) InspectorIconButton("hollowengine:textures/gui/icons/up.svg",
                        surfaceText("earlier"), "filter-up-$id") { state.shiftFilter(node, id, -1) }
                    if (index < chain.lastIndex) InspectorIconButton("hollowengine:textures/gui/icons/down.svg",
                        surfaceText("later"), "filter-down-$id") { state.shiftFilter(node, id, 1) }
                }
                if (modifier || spec is UiProjection) {
                    val entry = session?.componentEntry(animKey)
                    val shown = if (entry == null) enabled else session.shownComponentEnabled(animKey, enabled)
                    InspectorIconButton(if (shown) Eye else EyeOff, surfaceText(if (shown) "disable" else "enable"), "toggle-$id") {
                        if (node.isRemoved) return@InspectorIconButton
                        if (entry != null && (session.isRecording || session.isComponentEnabledAnimated(animKey))) {
                            session.editComponentEnabled(animKey, entry, !shown)
                        } else {
                            val data = SceneComponentData.encode(spec, !enabled) ?: return@InspectorIconButton
                            state.prefabDocument.edit(SceneEdit.Component(node.address, id, node.editComponentData(id, false), data))
                        }
                    }
                }
                if (node.hasDefaultComponent(id) && !node.isUnchangedDefault(id, spec)) {
                    InspectorIconButton(Reset, surfaceText("reset"), "reset-$id") {
                        state.prefabDocument.resetComponentToBase(node, id)
                    }
                }
                if (!primary && ComponentHierarchy.removalProblem(node, id) == null) {
                    InspectorIconButton(PartIcons.REMOVE, "hollowengine.gui.rig_editor.remove_attachment".lang, "remove-$id") {
                        removeComponent(state, node, id)
                    }
                }
            },
            onToggle = {
                expanded = !expanded
                if (expanded && !node.isRemoved) state.selectComponent(node.address, id)
            },
        ) {
            val current = state.animations.inspectorSpec(node, id, spec)
            if (current is Component) SceneComponentFields(state, node, id, current)
        }
    }
    SceneComponentMenu(state, node)
}

private fun Any.isFlowWidget() = this is UiRow || this is UiColumn || this is UiInlineFlow

private const val Eye = "hollowengine:textures/gui/icons/timeline/eye.svg"
private const val EyeOff = "hollowengine:textures/gui/icons/timeline/eye_off.svg"
private const val Reset = "hollowengine:textures/gui/icons/gizmo_rotate.svg"
