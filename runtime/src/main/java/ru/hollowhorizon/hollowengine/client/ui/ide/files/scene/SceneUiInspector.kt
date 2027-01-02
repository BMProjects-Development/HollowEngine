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
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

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
    val widget = node.config<UiWidget>(true)
    val key = "components-${node.address}"
    var expanded by remember(key) { mutableStateOf(false) }
    val entries = if (expanded) buildList {
        val existing = if (owner is Scene) owner.components.entries.toList() else visibleTreeComponents(node, node === state.root)
        for ((id, spec) in existing) {
            add(UiDropdownItem(componentLabel(spec, owner), mark = UiMenuParts.icon(componentIcon(spec))) {
                state.selectComponent(owner.ownerAddress, id)
            })
        }
        val choices = sceneComponentChoices(owner, false).filterNot {
            widget?.isType<UiBox>() == true && it.type == UiGap::class || !ui && UiWidget::class.java.isAssignableFrom(it.type.java)
        }
        val additions = componentTypeItems(choices, enabled = !state.prefabDocument.readOnly) { type ->
            val id = UUID.randomUUID()
            if (node.isRemoved) return@componentTypeItems
            val config = ComponentConfig(type)
            val initial = when (type.type) {
                UiFilter::class -> config.with("effect", UiFilterEffect.Grayscale(1f))
                    .with("backdrop", true).with("order", node.components.values.count { it.hasComponentType<UiFilter>() })
                UiBoxShadow::class -> SceneStyleModifiers.write(config, UiProps.Shadows, listOf(defaultShadow))
                UiTextEffects::class -> SceneStyleModifiers.write(config, UiProps.TextEffects, emptyList())
                else -> config
            }
            val encoded = initial.encode(true)
            if (state.prefabDocument.edit(SceneEdit.Component(owner.ownerAddress, id, null, encoded))) {
                state.selectComponent(owner.ownerAddress, id)
            }
        }
        additions.forEachIndexed { index, item ->
            add(if (index == 0 && existing.isNotEmpty()) item.copy(separatorBefore = true) else item)
        }
    } else emptyList()
    UiDropdown(key, Lang.Hollowengine.Gui.SceneUi.COMPONENTS.lang, expanded,
        { expanded = it }, entries, icon = PartIcons.ADD)
}

@Composable
internal fun SurfaceNodeSection(state: SceneEditorState, node: SceneObject) {
    state.prefabDocument.revision
    val widget = node.config<UiWidget>(true)
    val selected = state.selectedComponent
    val hasGap = node.hasType<UiGap>(true)
    val components = node.components.keys.mapNotNull { id ->
        val spec = state.config(node, id) ?: return@mapNotNull null
        if (!spec.isUiComponent() || spec.isType<UiBox>() || hasGap && spec.isFlowWidget()) null else id to spec
    }
    fun rank(spec: ComponentConfig) = when {
        spec.isType<UiWidget>() || spec.isType<UiSurface>() || spec.isType<UiGap>() -> 0
        spec.isType<UiSize>() -> 1
        spec.isType<UiFilter>() -> 3
        else -> 2
    }
    fun ComponentConfig.filter() = takeIf { it.isType<UiFilter>() && it.complete }
    val ordered = components.sortedWith(compareBy({ rank(it.second) }, { it.second.filter()?.get(UiFilter::backdrop) == false },
        { it.second.filter()?.get(UiFilter::order) ?: 0 }))
    val chains = ordered.filter { it.second.filter() != null }.groupBy { it.second[UiFilter::backdrop] }
    if (widget != null) {
        WidgetLayout(state, node)
        state.ui.current?.layouts?.get(node.address)?.anchor?.issue?.let { surfaceHint(surfaceText(it.name.lowercase())) }
    }
    for ((id, spec) in ordered) key(node, id) {
        val filter = spec.filter()
        val chain = filter?.let { chains[it[UiFilter::backdrop]] }.orEmpty()
        val index = chain.indexOfFirst { it.first == id }
        val title = if (filter != null) {
            val label = surfaceText(if (filter[UiFilter::backdrop]) "backdrop_chain" else "content_chain")
            val number = if (chain.size > 1) " ${index + 1}" else ""
            "[$label$number]: ${filter[UiFilter::effect].displayName()}"
        } else componentLabel(spec)
        var expanded by remember { mutableStateOf(rank(spec) == 0 || selected == id || spec.isType<UiTextStyle>()) }
        LaunchedEffect(selected) { if (selected == id) expanded = true }
        val modifier = spec.isType<UiWidgetModifier>()
        val primary = spec.isType<UiWidget>()
        val session = state.animations.session?.takeIf { state.animations.document?.readOnly == false }
        val animKey = AnimationComponentKey(PrefabOpEditor.relativePath(state.root, node), id)
        val enabled = node.componentEnabled(id)
        CollapsibleSection(
            title = if (spec.isType<UiSize>()) Lang.Hollowengine.Gui.SceneUi.CONSTRAINTS.lang else title,
            expanded = expanded, id = "component-$id", icon = componentIcon(spec),
            iconTint = when (spec.type.type) {
                UiPadding::class -> paddingTint
                UiMargin::class -> marginTint
                UiBorder::class -> borderTint
                else -> null
            },
            collapsible = !spec.isType<UiInputTransparent>(),
            trailing = {
                if (index >= 0 && chain.size > 1) {
                    if (index > 0) InspectorIconButton(Assets.Hollowengine.Textures.Gui.Icons.UP_ID,
                        Lang.Hollowengine.Gui.SceneUi.EARLIER.lang, "filter-up-$id") { state.shiftFilter(node, id, -1) }
                    if (index < chain.lastIndex) InspectorIconButton(Assets.Hollowengine.Textures.Gui.Icons.DOWN_ID,
                        Lang.Hollowengine.Gui.SceneUi.LATER.lang, "filter-down-$id") { state.shiftFilter(node, id, 1) }
                }
                if (modifier || spec.isType<UiProjection>()) {
                    val entry = session?.componentEntry(animKey)
                    val shown = if (entry == null) enabled else session.shownComponentEnabled(animKey, enabled)
                    InspectorIconButton(if (shown) Eye else EyeOff, surfaceText(if (shown) "disable" else "enable"), "toggle-$id") {
                        if (node.isRemoved) return@InspectorIconButton
                        if (entry != null && (session.isRecording || session.isComponentEnabledAnimated(animKey))) {
                            session.editComponentEnabled(animKey, entry, !shown)
                        } else {
                            val data = node.editComponentData(id, false)?.apply { putBoolean("enabled", !enabled) } ?: return@InspectorIconButton
                            state.prefabDocument.edit(SceneEdit.Component(node.address, id, node.editComponentData(id, false), data))
                        }
                    }
                }
                if (node.hasDefaultComponent(id) && !node.isUnchangedDefault(id, spec)) {
                    InspectorIconButton(Reset, Lang.Hollowengine.Gui.SceneUi.RESET.lang, "reset-$id") {
                        state.prefabDocument.resetComponentToBase(node, id)
                    }
                }
                if (!primary && ComponentHierarchy.removalProblem(node, id) == null) {
                    InspectorIconButton(PartIcons.REMOVE, Lang.Hollowengine.Gui.RigEditor.REMOVE_ATTACHMENT.lang, "remove-$id") {
                        removeComponent(state, node, id)
                    }
                }
            },
            onToggle = {
                expanded = !expanded
                if (expanded && !node.isRemoved) state.selectComponent(node.address, id)
            },
        ) {
            SceneComponentFields(state, node, id, spec)
        }
    }
    SceneComponentMenu(state, node)
}

private fun Any.isFlowWidget() = this.hasComponentType<UiRow>() || this.hasComponentType<UiColumn>() || this.hasComponentType<UiInlineFlow>()

private const val Eye = Assets.Hollowengine.Textures.Gui.Icons.Timeline.EYE_ID
private const val EyeOff = Assets.Hollowengine.Textures.Gui.Icons.Timeline.EYE_OFF_ID
private const val Reset = Assets.Hollowengine.Textures.Gui.Icons.GIZMO_ROTATE_ID
