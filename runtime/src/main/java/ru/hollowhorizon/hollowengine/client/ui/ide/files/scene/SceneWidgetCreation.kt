package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import ru.hollowhorizon.hollowengine.client.ui.ide.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.EditorAssetRegistry
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorAssetRequest
import ru.hollowhorizon.hollowengine.client.ui.px
import ru.hollowhorizon.hollowengine.client.ui.style.UiProps
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.client.ui.UiAlign as Alignment

internal fun SceneObject.isUiNode() = componentOfType<UiWidget>(true) != null || UiHierarchy.surfaceOf(this) != null

internal fun Any.isUiComponent() = this is UiWidget || this is UiWidgetModifier ||
    this is UiSurface || this is UiProjection || this is UiMarker

/** Author defaults on the new branch so preview, save and undo have the same values. */
internal fun insertWidget(
    state: SceneEditorState, parent: SceneObject, name: String, widget: UiWidget, label: String,
): Boolean {
    val prefab = Scene(SceneContext.SERVER_DATA).use { scene ->
        val surface = scene.create("surface").apply { attach(UiSurface()) }
        val node = surface.create(name)
        when (widget) {
            is UiText -> widget.text = label
            is UiButton -> widget.label = label
            is UiSceneView -> widget.autoFrame = true
        }
        node.attach(widget)
        if (parent.hasEnabledComponent<UiSurface>() || parent.hasEnabledComponent<UiBox>()) {
            val align = node.addComponent<UiAlign>()
            SceneStyleModifiers.write(align, UiProps.AlignHorizontal, Alignment.CENTER)
            SceneStyleModifiers.write(align, UiProps.AlignVertical, Alignment.CENTER)
        }
        if (widget is UiSceneView || widget is UiContainer || widget is UiImage) {
            val size = node.addComponent<UiSize>()
            val side = if (widget is UiImage) 64 else 120
            SceneStyleModifiers.write(size, UiProps.Width, if (widget is UiImage) side.px else 160.px)
            SceneStyleModifiers.write(size, UiProps.Height, side.px)
        }
        ScenePrefab.capture(node)
    }
    if (!insertBranch(state, parent, prefab.insertion(parent, name))) return false
    state.ui.switch(SurfaceMode.UI, (UiHierarchy.surfaceOf(parent) ?: state.root).address)
    return true
}

internal val uiImageExtensions get() = (EditorAssetRegistry.dotExtensionsOf("texture") + ".svg").distinct()

private fun HollowIdeFileDrag.texture() = !isDirectory &&
    uiImageExtensions.any { path.endsWith(it, true) }

internal fun canDropSceneAsset(target: SceneObject, file: HollowIdeFileDrag): Boolean {
    if (!target.isUiNode()) return SceneAssetDrop.accepts(file, target)
    val widget = target.componentOfType<UiWidget>(true)
    if (widget is UiImage) return file.texture()
    if (widget is UiSceneView) return SceneAssetDrop.accepts(file)
    return (widget is UiContainer || target.hasEnabledComponent<UiSurface>()) &&
        (SceneAssetDrop.accepts(file) || file.texture())
}

internal fun setViewSource(state: SceneEditorState, target: SceneObject, view: UiSceneView, source: String?) {
    state.ui.edits.change(target, view.componentId, view.edited {
        this.source = source?.let(::SceneSource)
        autoFrame = true
    })
    state.selectNode(target.address)
    state.ui.switch(SurfaceMode.UI)
}

internal fun dropUiAsset(state: SceneEditorState, target: SceneObject, file: HollowIdeFileDrag): Boolean {
    val image = file.texture()
    val asset = (if (image) SceneAssetDrop.assetPathReference(file.path) else SceneAssetDrop.assetReference(file))
        ?: return false
    val name = file.path.substringAfterLast('/').substringBeforeLast('.')
    when (val widget = target.componentOfType<UiWidget>(true)) {
        is UiImage -> state.ui.edits.change(target, widget.componentId, widget.edited {
            texture = asset
            setRefAddress("surface", null)
        })
        is UiSceneView -> setViewSource(state, target, widget, asset)
        else -> {
            if (file.path.endsWith(ScenePrefab.EXTENSION, true)) {
                val prefab = SceneAssetDrop.read(file.path) ?: return false
                val evaluated = ScenePrefabs.evaluate(prefab, side = target.scene.context.side)
                if (evaluated.root.components.values.any { SceneComponentData.readPrefab(it).data is UiWidget }) {
                    val edit = SceneAssetDrop.mountInsertion(file, target) ?: return false
                    return insertBranch(state, target, edit)
                }
            }
            val content = if (image) UiImage(asset) else UiSceneView(SceneSource(asset))
            return insertWidget(state, target, name, content, name)
        }
    }
    return true
}

internal fun viewSourceItems(state: SceneEditorState, node: SceneObject, view: UiSceneView): List<UiDropdownItem> {
    val current = view.source?.location
    return buildList {
        add(UiDropdownItem(surfaceText("view_asset")) {
            val extensions = listOf("model", "prefab", "vfx").flatMap(EditorAssetRegistry::extensionsOf)
            IdeInspectorHost.pickAsset(InspectorAssetRequest(surfaceText("view_asset"),
                IdeInspectorHost.assets(extensions), current.orEmpty()) { setViewSource(state, node, view, it) })
        })
        if (current != null) {
            add(UiDropdownItem(surfaceText("open_asset")) { IdeInspectorHost.openAsset(current) })
            add(UiDropdownItem(surfaceText("unlink")) { setViewSource(state, node, view, null) })
        }
    }
}
