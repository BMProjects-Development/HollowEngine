package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.AnimationComponentKey
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.style.*
import ru.hollowhorizon.hollowengine.client.ui.render.isSliced
import ru.hollowhorizon.hollowengine.common.ui.HudPlacement
import ru.hollowhorizon.hollowengine.common.ui.hud.VanillaHudLayers
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSize
import ru.hollowhorizon.hollowengine.common.ui.scene.UiImage
import ru.hollowhorizon.hollowengine.common.ui.scene.UiAlign
import ru.hollowhorizon.hollowengine.common.ui.scene.UiBorder
import java.util.UUID
import ru.hollowhorizon.hollowengine.client.render.DebugLines
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.*
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanel
import ru.hollowhorizon.hollowengine.common.ui.UiDefinitionRegistry
import net.minecraft.resources.ResourceLocation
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
        if (panel.interactive && panel.reach > 0) sphere(center, panel.reach, 0xffe6ad54.toInt())
    }
}

@Composable
internal fun surfaceHint(text: String) = Text(text, tags = listOf("insp-hint"))

@Composable
internal fun SceneComponentMenu(state: SceneEditorState, node: SceneObject) {
    val ui = node.isUiNode()
    val widget = node.componentOfType<UiWidget>(true)
    val key = "components-${node.address}"
    var expanded by remember(key) { mutableStateOf(false) }
    val entries = if (expanded) buildList {
        val existing = visibleTreeComponents(node, node === state.root)
        for ((id, spec) in existing) {
            add(UiDropdownItem(componentLabel(spec), mark = UiMenuParts.icon(componentIcon(spec))) {
                state.selectComponent(node.address, id)
            })
        }
        val choices = sceneComponentChoices(node, false).filterNot {
            widget is UiBox && it is UiGap || !ui && it is UiWidget
        }
        val additions = componentItems(choices, enabled = !state.prefabDocument.readOnly) { spec ->
            val id = UUID.randomUUID()
            when (spec) {
                is UiBoxShadow -> SceneStyleModifiers.write(spec, UiProps.Shadows, listOf(defaultShadow))
                is UiTextEffects -> SceneStyleModifiers.write(spec, UiProps.TextEffects, emptyList())
            }
            val encoded = SceneComponentData.encode(spec, true) ?: return@componentItems
            if (state.prefabDocument.edit(SceneEdit.Component(node.address, id, null, encoded))) {
                state.selectComponent(node.address, id)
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
    val ordered = components.sortedWith(compareBy({ rank(it.value) }, { (it.value as? UiFilter)?.order ?: 0 }))
    if (widget != null) {
        WidgetLayout(state, node)
        state.ui.current?.layouts?.get(node.address)?.anchor?.issue?.let { surfaceHint(surfaceText(it.name.lowercase())) }
    }
    for ((id, spec) in ordered) key(id) {
        val title = componentLabel(spec)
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
                if (modifier || spec is UiProjection) {
                    val entry = session?.componentEntry(animKey)
                    val shown = if (entry == null) enabled else session.shownComponentEnabled(animKey, enabled)
                    InspectorIconButton(if (shown) Eye else EyeOff, surfaceText(if (shown) "disable" else "enable"), "toggle-$id") {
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
                if (expanded) state.selectComponent(node.address, id)
            },
        ) {
            val current = state.animations.inspectorSpec(node, id, spec)
            SurfaceComponentFields(state, node, id, current)
        }
    }
    SceneComponentMenu(state, node)
}

private fun Any.isFlowWidget() = this is UiRow || this is UiColumn || this is UiInlineFlow

private const val Eye = "hollowengine:textures/gui/icons/timeline/eye.svg"
private const val EyeOff = "hollowengine:textures/gui/icons/timeline/eye_off.svg"
private const val Reset = "hollowengine:textures/gui/icons/gizmo_rotate.svg"

@Composable
private fun SurfaceComponentFields(state: SceneEditorState, node: SceneObject, id: UUID, current: Any) {
    state.prefabDocument.revision
    val ui = state.ui
    fun change(next: Any) = ui.edits.change(node, id, next)
    val excluded = when (current) {
        is UiAnchor -> setOf("targetPoint", "selfPoint")
        is UiSize -> setOf("width", "height", "minWidth", "minHeight", "maxWidth", "maxHeight")
        is UiAction -> if (current.action == SurfaceAction.EVENT) setOf("target") else setOf("event", "server")
        is UiTextEffects -> setOf("textEffects")
        is UiFilter -> if (current.effect is UiFilterEffect.Shader) setOf("effect", "order") else setOf("effect", "order", "surfaces")
        is UiPanel -> if (current.interactive) setOf("panel", "source") else setOf("panel", "source", "reach")
        is ScreenProjection -> setOf("source", "hudLayer", "placement")
        is UiMarker -> if (current.clampToEdge) emptySet() else setOf("edgeInset")
        is UiScriptPanel -> setOf("panel")
        is UiSurface -> buildSet {
            addAll(listOf("resolution", "background", "refreshRate", "theme", "stylesheet"))
            if (current.resolution == null) add("fit")
        }
        is UiTextStyle -> setOf("foreground", "fontSize")
        is UiSceneView -> setOf("source", "transparent", "cameraPosition", "cameraRotation")
        is UiImage -> setOf("texture", "slice", "surface")
        is UiPivot -> setOf("pivot")
        else -> emptySet()
    }
    when (current) {
        is UiSurface -> SurfaceOptions(state, node, id, current)
        is UiCorners -> {
            NumberField((SceneStyleModifiers.read(current, UiProps.BorderRadius) ?: 0f).toDouble(),
                "radius-$id", surfaceText("radius"), min = 0.0, onGestureStart = state::beginGesture,
                onGestureEnd = state::endGesture) { value ->
                change(current.edited { SceneStyleModifiers.write(this, UiProps.BorderRadius, value.toFloat()) })
            }
            return
        }
        is UiBoxShadow -> {
            ShadowFields(state, node, id, current)
            return
        }
        is UiBackground -> {
            PaintFields(state, node, id, current)
            return
        }
        is UiSize -> SizeLimits(state, node, id, current)
        is UiGap -> {
            GapField(state, node, id, current)
            return
        }
        is UiContainer -> if (current.isFlowWidget()) {
            GapField(state, node, remember(node) { UUID.randomUUID() }, null)
            return
        }
        is UiScriptPanel, is UiPanel -> {
            val panel = if (current is UiPanel) current.panel else (current as UiScriptPanel).panel
            VfxAssetRow(surfaceText("panel_id"), panel, id = "panel-$id",
                candidates = { UiDefinitionRegistry.panelIds.map { it.toString() }.sorted() },
                exists = { ResourceLocation.tryParse(it)?.let(UiDefinitionRegistry::panel) != null }) { path ->
                if (current is UiPanel) change(current.edited { this.panel = path })
                else change((current as UiScriptPanel).edited { this.panel = path })
            }
        }
        is UiTextStyle -> ColorSwatch("foreground-$id", surfaceText("text_color"),
            SceneStyleModifiers.read(current, UiProps.Foreground)) {
            change(current.edited { SceneStyleModifiers.write(this, UiProps.Foreground, it) })
        }
        is UiImage -> if (current.refAddress("surface") == null) VfxAssetRow(surfaceText("texture"), current.texture, uiImageExtensions, id = "texture-$id") {
            change(current.edited { texture = it; setRefAddress("surface", null) })
        }
        is UiSceneView -> {
            SceneSourceSection("view-$id", surfaceText("view_asset"), surfaceText("view_asset"),
                surfaceText("unlink"), current.source?.location.orEmpty()) { path ->
                change(current.edited { source = path?.let(::SceneSource); autoFrame = true })
            }
        }
        is ScreenProjection -> {
            val source = (node.component(id) as? UiProjection)?.resolveSurface()?.sceneObject
            if (source == null && current.refAddress("source") != null) surfaceHint(surfaceText("missing_target"))
        }
        is UiAnchor -> if (current.refAddress("target")?.let(node::resolveAddress) == null && current.refAddress("target") != null)
            surfaceHint(surfaceText("missing_target"))
        is UiPadding, is UiMargin, is UiBorder, is UiOpacity, is UiLayer, is UiAlign -> {
            if (ModifierFields(state, node, id, current)) {
                if (current is UiBorder) {
                    var all by remember { mutableStateOf(false) }
                    CollapsibleSection(surfaceText("details"), all, "details-$id", onToggle = { all = !all }) {
                        val codec = ComponentJson.serializerOf(current) ?: return@CollapsibleSection
                        val fields = ComponentJson.encode(current, codec) ?: return@CollapsibleSection
                        AutoFields(ComponentJson.idOf(current), codec.descriptor, fields, "/$id") {
                            ComponentJson.decode(codec, it)?.let(::change)
                        }
                    }
                }
                return
            }
        }
    }
    if (current is UiTextStyle) FontSizeField(state, node, id, current)
    val descriptor = ComponentJson.serializerOf(current) ?: return
    val json = ComponentJson.encode(current, descriptor) ?: return
    val session = state.animations.session?.takeIf { state.animations.document?.readOnly == false }
    val animated = session?.let {
        val key = AnimationComponentKey(PrefabOpEditor.relativePath(state.root, node), id)
        val paths = ComponentFields.animatable(current).mapTo(hashSetOf()) { it.name }
        object : AnimatedFields {
            override fun isAnimated(name: String) = if (name in paths) it.isAnimated(key, name) else null
            override fun toggle(name: String) = it.toggle(key, name)
        }
    }
    CompositionLocalProvider(LocalInspectorSceneOwner provides node, LocalAnimatedFields provides animated,
        LocalVfxFieldFocus provides { state.animations.focusField(node, id, it) },
        LocalVfxDriven provides { state.animations.drivenValue(node, id, it) },
    ) {
        AutoFields(ComponentJson.idOf(current), descriptor.descriptor, json, "/$id", excluded = excluded) {
            ComponentJson.decode(descriptor, it)?.let(::change)
        }
        if (current is UiTextEffects) {
            TextEffectFields(id, current, ::change)
        }
        if (current is UiText || current is UiButton) {
            val text = node.componentOfType<UiTextStyle>(true)
            if (text == null) {
                val styleId = remember(node) { UUID.randomUUID() }
                ColorSwatch("new-text-$id", surfaceText("text_color"), null) {
                    ui.edits.write(node, styleId, UiTextStyle().apply { SceneStyleModifiers.write(this, UiProps.Foreground, it) })
                }
            }
        }
        if (current is ScreenProjection) {
            val layers = remember { VanillaHudLayers.all.map { it.toString() }.sorted() }
            TextRow(surfaceText("hud_layer"), current.hudLayer.orEmpty(), "hud-$id",
                completions = assetCompletions(layers), help = surfaceText("hud_hint")) { name ->
                change(current.edited { hudLayer = name.takeIf { it.isNotBlank() } })
            }
            if (!current.hudLayer.isNullOrBlank()) {
                PillFlow {
                    for (placement in HudPlacement.entries) {
                        Pill(surfaceText("hud_${placement.name.lowercase()}"), current.placement == placement,
                            "hud-$id-$placement") { change(current.edited { this.placement = placement }) }
                    }
                }
            }
        }
        if (current is UiImage && current.fit.isSliced && !current.texture.endsWith(".svg", true)) SliceFields(state, node, id, current)
        if (current is UiProjection || current is UiImage) {
            val field = if (current is UiImage) "surface" else "source"
            var other by remember(id) { mutableStateOf((current as Component).refAddress(field) != null) }
            CollapsibleSection(surfaceText("other_source"), other, "source-$id", onToggle = { other = !other }) {
                AutoFields(ComponentJson.idOf(current), descriptor.descriptor, json, "/$id", excluded = json.keys - field) {
                    ComponentJson.decode(descriptor, it)?.let(::change)
                }
            }
        }
        if (current is UiSceneView || current is UiSurface) {
            var advanced by remember { mutableStateOf(false) }
            CollapsibleSection(surfaceText(if (current is UiSceneView) "camera" else "advanced"), advanced,
                "extra-$id", onToggle = { advanced = !advanced }) {
                val extras = if (current is UiSceneView) setOf("cameraPosition", "cameraRotation") else
                    setOf("refreshRate")
                if (current is UiSurface) {
                    for (theme in listOf(true, false)) {
                        val label = surfaceText(if (theme) "theme" else "stylesheet")
                        FieldLabel(label, null)
                        AssetPathField((if (theme) current.theme else current.stylesheet).orEmpty(), label,
                            "style-$id-$theme", { it.assets(listOf(".hss")) }, canOpen = true) { path ->
                            val name = path.takeIf { it.isNotBlank() }
                            change(current.edited { if (theme) this.theme = name else stylesheet = name })
                        }
                    }
                }
                AutoFields(ComponentJson.idOf(current), descriptor.descriptor, json, "/$id", excluded = json.keys - extras) {
                    ComponentJson.decode(descriptor, it)?.let(::change)
                }
            }
        }
    }
    if (current is UiAnchor || current is UiPivot) {
        if (ui.mode == SurfaceMode.UI) ToggleRow(surfaceText("keep"), ui.keep) { ui.keep = it }
    }
    when (current) {
        is UiAnchor -> {
            Button(surfaceText("pick"), "pick-$id", active = ui.targeting) {
                val source = UiHierarchy.surfaceOf(node) ?: state.root
                ui.switch(SurfaceMode.UI, source.address)
                ui.targeting = !ui.targeting
            }
            PointGrid(state, "$id-self", SurfaceHandle.SELF, current.selfPoint) {
                ui.edits.change(node, id, current.edited { selfPoint = it })
            }
            PointGrid(state, "$id-target", SurfaceHandle.TARGET, current.targetPoint) {
                ui.edits.change(node, id, current.edited { targetPoint = it })
            }
        }
        is UiPivot -> {
            val item = ui.current?.layouts?.get(node.address)
            val pivot = SceneStyleModifiers.read(current, UiProps.Pivot) ?: UiTransformPivot.Center
            fun unit(v: UiLength, length: Float?) = if (v is UiLength.Percent) v.value
                else length?.takeIf { it > 0 }?.let { v.resolve(it) / it } ?: 0f
            PointGrid(state, "$id-pivot", SurfaceHandle.PIVOT,
                AnchorPoint(unit(pivot.x, item?.rect?.width), unit(pivot.y, item?.rect?.height))) {
                val next = pivot.copy(x = UiLength.Percent(it.x), y = UiLength.Percent(it.y))
                ui.edits.change(node, id, current.edited { SceneStyleModifiers.write(this, UiProps.Pivot, next) })
            }
        }
        is UiFilter -> FilterSection(state, node, id, current)
    }
}

@Composable
private fun PointGrid(state: SceneEditorState, id: String, kind: SurfaceHandle, value: AnchorPoint, change: (AnchorPoint) -> Unit) {
    val ui = state.ui
    val label = surfaceText(kind.name.lowercase())
    Row(tags = listOf("insp-input-row")) {
        Column(modifier = Modifier.gap(1.px)) {
            for (y in 0..2) Row(modifier = Modifier.gap(1.px)) {
                for (x in 0..2) {
                    val point = AnchorPoint(x / 2f, y / 2f)
                    Box(
                        id = "$id-$x-$y",
                        tags = if (point == value) listOf("insp-point", "active") else listOf("insp-point"),
                        modifier = Modifier.input(hoverable = true, clickable = true).cursor(UiCursorShape.HAND)
                            .tooltipOnHover("$label · ${x * 50}% × ${y * 50}%").onClick {
                                ui.edits.preferred = kind
                                change(point)
                                it.consume()
                            },
                    )
                }
            }
        }
        Column(modifier = Modifier.size(0.px).grow(1f).gap(2.px)) {
            if (kind != SurfaceHandle.PIVOT) {
                Text(label, id = "$id-handle", tags = listOf("insp-label"),
                    modifier = Modifier.input(hoverable = true, clickable = true).cursor(UiCursorShape.HAND)
                        .onClick { ui.edits.preferred = kind; it.consume() })
            }
            Row(modifier = Modifier.size(100.percent).gap(2.px)) {
                for (axis in listOf("X", "Y")) {
                    NumberField(
                        (if (axis == "X") value.x else value.y).toDouble(), "$id-$axis", axis,
                        min = 0.0, max = 1.0, step = 0.01, modifier = Modifier.size(0.px).grow(1f),
                        onGestureStart = { ui.edits.preferred = kind; state.beginGesture() },
                        onGestureEnd = state::endGesture,
                    ) {
                        change(if (axis == "X") value.copy(x = it.toFloat()) else value.copy(y = it.toFloat()))
                    }
                }
            }
        }
    }
}
