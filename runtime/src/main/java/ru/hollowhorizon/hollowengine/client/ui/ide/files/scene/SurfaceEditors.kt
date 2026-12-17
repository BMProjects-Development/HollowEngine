package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.entity.ComponentEditors
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.style.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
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

internal fun ComponentEditors.registerSurfaceEditors() {
    registerLayoutEditors()
    registerPaintEditors()
    registerAnchorEditors()
    register(UiSurface::class) {
        SurfaceOptions(state, node, id, current)
        Fields(exclude = buildSet {
            addAll(listOf("resolution", "background", "refreshRate", "theme", "stylesheet"))
            if (current.resolution == null) add("fit")
        })
        Details("advanced") {
            for (theme in listOf(true, false)) {
                val label = surfaceText(if (theme) "theme" else "stylesheet")
                FieldLabel(label, null)
                AssetPathField((if (theme) current.theme else current.stylesheet).orEmpty(), label,
                    "style-$id-$theme", { it.assets(listOf(".hss")) }, canOpen = true) { path ->
                    val name = path.takeIf { it.isNotBlank() }
                    change(current.edited { if (theme) this.theme = name else stylesheet = name })
                }
            }
            Fields(only = setOf("refreshRate"))
        }
    }
    register(ScreenProjection::class) {
        val source = (node.component(id) as? UiProjection)?.resolveSurface()
        if (source == null && current.refAddress("source") != null) surfaceHint(surfaceText("missing_target"))
        Fields(exclude = setOf("source", "hudLayer", "placement"))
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
        Source("source")
    }
    register(UiMarker::class) {
        Fields(exclude = if (current.clampToEdge) emptySet() else setOf("edgeInset"))
    }
    register(UiPanel::class) {
        Panel(current.panel) { path -> change(current.edited { panel = path }) }
        var open by remember(id) { mutableStateOf(false) }
        fun label(mode: UiPanelBackdrop) = surfaceText("panel_${mode.name.lowercase()}")
        surfaceHint(surfaceText("panel_backdrop"))
        UiDropdown("panel-backdrop-$id", label(current.backdrop), open, { open = it },
            UiPanelBackdrop.entries.map { mode ->
                UiDropdownItem(label(mode), mark = UiMenuParts.radio(current.backdrop == mode)) {
                    change(current.edited { backdrop = mode })
                }
            })
        Fields(exclude = buildSet {
            addAll(listOf("panel", "source", "backdrop"))
            if (!current.interactive) add("reach")
        })
        Source("source")
    }
    register(UiScriptPanel::class) {
        Panel(current.panel) { path -> change(current.edited { panel = path }) }
        Fields(exclude = setOf("panel"))
    }
    register(UiSceneView::class) {
        val camera = setOf("cameraPosition", "cameraRotation")
        Fields(exclude = camera + "transparent")
        Details("camera") { Fields(only = camera) }
    }
    register(UiImage::class) {
        TextureSourceField(state, node, "texture-$id", surfaceText("texture"),
            current.provider ?: TextureSource.Asset(current.texture), current.refAddress("surface"), uiImageExtensions) { source ->
            change(current.edited {
                provider = source as? TextureSource.Output
                texture = (source as? TextureSource.Asset)?.location.orEmpty()
                setRefAddress("surface", null)
            })
        }
        Fields(exclude = setOf("texture", "slice", "surface", "provider"))
        if (current.fit.isSliced && !current.texture.endsWith(".svg", true)) SliceFields(state, node, id, current)
    }
    register(UiAction::class) {
        Fields(exclude = if (current.action == SurfaceAction.EVENT) setOf("target") else setOf("event", "server"))
    }
    register(UiText::class) { TextContent() }
    register(UiButton::class) { TextContent() }
}

@Composable
private fun SceneComponentScope<*>.TextContent() {
    Fields()
    if (node.componentOfType<UiTextStyle>(true) != null) return
    val styleId = remember(node) { UUID.randomUUID() }
    ColorSwatch("new-text-$id", surfaceText("text_color"), null) {
        state.ui.edits.write(node, styleId, UiTextStyle().apply { SceneStyleModifiers.write(this, UiProps.Foreground, it) })
    }
}

@Composable
private fun SceneComponentScope<*>.Panel(panel: String, onChange: (String) -> Unit) {
    VfxAssetRow(surfaceText("panel_id"), panel, id = "panel-$id",
        candidates = { UiDefinitionRegistry.panelIds.map { it.toString() }.sorted() },
        exists = { ResourceLocation.tryParse(it)?.let(UiDefinitionRegistry::panel) != null },
        onChange = onChange)
}

@Composable
private fun SceneComponentScope<*>.Source(field: String) {
    var other by remember(id) { mutableStateOf(current.refAddress(field) != null) }
    CollapsibleSection(surfaceText("other_source"), other, "source-$id", onToggle = { other = !other }) {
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
