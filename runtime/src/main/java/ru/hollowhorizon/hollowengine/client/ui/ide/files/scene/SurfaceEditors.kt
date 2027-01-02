package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.entity.ComponentEditors
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.style.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxAssetRow
import ru.hollowhorizon.hollowengine.client.ui.render.isSliced
import ru.hollowhorizon.hollowengine.common.ui.HudPlacement
import ru.hollowhorizon.hollowengine.common.ui.UiDefinitionRegistry
import ru.hollowhorizon.hollowengine.common.ui.hud.VanillaHudLayers
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanel
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanelBackdrop
import ru.hollowhorizon.hollowengine.common.ui.scene.UiImage
import java.util.UUID
import ru.hollowhorizon.hollowengine.generated.Lang

internal fun ComponentEditors.registerSurfaceEditors() {
    registerLayoutEditors()
    registerPaintEditors()
    registerAnchorEditors()
    register(UiSurface::class) {
        SurfaceOptions(state, node, id, current)
        Fields(exclude = buildSet {
            addAll(listOf("resolution", "background", "refreshRate", "theme", "stylesheet"))
            if (current[UiSurface::resolution] == null) add("fit")
        })
        Details("advanced") {
            for (theme in listOf(true, false)) {
                val label = surfaceText(if (theme) "theme" else "stylesheet")
                FieldLabel(label, null)
                AssetPathField((if (theme) current[UiSurface::theme] else current[UiSurface::stylesheet]).orEmpty(), label,
                    "style-$id-$theme", { it.assets(listOf(".hss")) }, canOpen = true) { path ->
                    val name = path.takeIf { it.isNotBlank() }
                    change(current.with(if (theme) UiSurface::theme else UiSurface::stylesheet, name))
                }
            }
            Fields(only = setOf("refreshRate"))
        }
    }
    register(ScreenProjection::class) {
        val source = current.refAddress("source")?.let(node::resolveAddress)?.config<UiSurface>()
        if (source == null && current.refAddress("source") != null) surfaceHint(Lang.Hollowengine.Gui.SceneUi.MISSING_TARGET.lang)
        Fields(exclude = setOf("source", "hudLayer", "placement"))
        val layers = remember { VanillaHudLayers.all.map { it.toString() }.sorted() }
        TextRow(Lang.Hollowengine.Gui.SceneUi.HUD_LAYER.lang, current[ScreenProjection::hudLayer].orEmpty(), "hud-$id",
            completions = assetCompletions(layers), help = Lang.Hollowengine.Gui.SceneUi.HUD_HINT.lang) { name ->
            change(current.with(ScreenProjection::hudLayer, name.takeIf { it.isNotBlank() }))
        }
        if (!current[ScreenProjection::hudLayer].isNullOrBlank()) {
            PillFlow {
                for (placement in HudPlacement.entries) {
                    Pill(surfaceText("hud_${placement.name.lowercase()}"), current[ScreenProjection::placement] == placement,
                        "hud-$id-$placement") { change(current.with(ScreenProjection::placement, placement)) }
                }
            }
        }
        Source("source")
    }
    register(UiMarker::class) {
        Fields(exclude = if (current[UiMarker::clampToEdge]) emptySet() else setOf("edgeInset"))
    }
    register(UiPanel::class) {
        Panel(current[UiPanel::panel]) { path -> change(current.with(UiPanel::panel, path)) }
        var open by remember(id) { mutableStateOf(false) }
        fun label(mode: UiPanelBackdrop) = surfaceText("panel_${mode.name.lowercase()}")
        surfaceHint(Lang.Hollowengine.Gui.SceneUi.PANEL_BACKDROP.lang)
        UiDropdown("panel-backdrop-$id", label(current[UiPanel::backdrop]), open, { open = it },
            UiPanelBackdrop.entries.map { mode ->
                UiDropdownItem(label(mode), mark = UiMenuParts.radio(current[UiPanel::backdrop] == mode)) {
                    change(current.with(UiPanel::backdrop, mode))
                }
            })
        Fields(exclude = buildSet {
            addAll(listOf("panel", "source", "backdrop"))
            if (!current[UiPanel::interactive]) add("reach")
        })
        Source("source")
    }
    register(UiScriptPanel::class) {
        Panel(current[UiScriptPanel::panel]) { path -> change(current.with(UiScriptPanel::panel, path)) }
        Fields(exclude = setOf("panel"))
    }
    register(UiSceneView::class) {
        CameraSource()
        if (current.refAddress("camera") == null) {
            Fields(only = setOf("fov"))
            Details("camera") { Fields(only = setOf("cameraPosition", "cameraRotation")) }
        }
    }
    register(UiImage::class) {
        ImageSourceField(state.root, node, id, current) { state.ui.edits.change(node, id, it) }
        Fields(exclude = setOf("texture", "slice", "surface", "provider"))
        if (current[UiImage::fit].isSliced && !current[UiImage::texture].endsWith(".svg", true)) SliceFields(state, node, id, current)
    }
    register(UiAction::class) {
        Fields(exclude = if (current[UiAction::action] == SurfaceAction.EVENT) setOf("target") else setOf("event", "server"))
    }
    register(UiText::class) { TextContent() }
    register(UiButton::class) { TextContent() }
}

@Composable
private fun SceneComponentScope<*>.TextContent() {
    Fields()
    if (node.config<UiTextStyle>(true) != null) return
    val styleId = remember(node) { UUID.randomUUID() }
    ColorSwatch("new-text-$id", Lang.Hollowengine.Gui.SceneUi.TEXT_COLOR.lang, null) {
        state.ui.edits.write(node, styleId, SceneStyleModifiers.write(ComponentConfig.of<UiTextStyle>(), UiProps.Foreground, it))
    }
}

@Composable
private fun SceneComponentScope<*>.Panel(panel: String, onChange: (String) -> Unit) {
    VfxAssetRow(Lang.Hollowengine.Gui.SceneUi.PANEL_ID.lang, panel, id = "panel-$id",
        candidates = { UiDefinitionRegistry.panelIds.map { it.toString() }.sorted() },
        exists = { ResourceLocation.tryParse(it)?.let(UiDefinitionRegistry::panel) != null },
        onChange = onChange)
}

@Composable
private fun SceneComponentScope<*>.Source(field: String) {
    var other by remember(id) { mutableStateOf(current.refAddress(field) != null) }
    CollapsibleSection(Lang.Hollowengine.Gui.SceneUi.OTHER_SOURCE.lang, other, "source-$id", onToggle = { other = !other }) {
        Fields(only = setOf(field))
    }
}

@Composable
internal fun SceneComponentScope<*>.Details(label: String, content: @Composable () -> Unit) {
    var expanded by remember(id) { mutableStateOf(false) }
    CollapsibleSection(surfaceText(label), expanded, "extra-$id", onToggle = { expanded = !expanded }) {
        content()
    }
}
