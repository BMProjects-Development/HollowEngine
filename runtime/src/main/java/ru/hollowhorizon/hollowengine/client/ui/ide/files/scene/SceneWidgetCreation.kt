package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import ru.hollowhorizon.hollowengine.client.ui.ide.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.EditorAssetRegistry
import ru.hollowhorizon.hollowengine.client.ui.px
import ru.hollowhorizon.hollowengine.client.ui.style.UiProps
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.client.ui.UiAlign as Alignment

internal fun SceneObject.isUiNode() = componentOfType<UiWidget>(true) != null || UiHierarchy.surfaceOf(this) != null

internal fun Any.isUiComponent() = this is UiWidget || this is UiWidgetModifier ||
    this is UiSurface || this is UiProjection || this is UiMarker

/** Author defaults on the new branch so preview, save and undo have the same values. */
internal fun insertWidget(
    state: SceneEditorState, parent: SceneObject, name: String, widget: UiWidget, label: String,
    content: SceneSource? = null,
): Boolean {
    val prefab = Scene(SceneContext.SERVER_DATA).use { scene ->
        val surface = scene.create("surface").apply { attach(UiSurface()) }
        val node = surface.create(name)
        when (widget) {
            is UiText -> widget.text = label
            is UiButton -> widget.label = label
        }
        node.attach(widget)
        if (content != null) node.create("content").setSceneSource(content)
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
    if (widget is UiSceneView) return SceneAssetDrop.accepts(file, target)
    if (file.path.endsWith(ScenePrefab.EXTENSION, true)) {
        val id = SceneAssetDrop.assetReference(file) ?: return false
        val asset = ScenePrefabs.get(id, target.scene.context.side) ?: return false
        if (asset.ownerType != PrefabOwner.OBJECT) return false
        val evaluated = ScenePrefabs.evaluate(asset, side = target.scene.context.side)
        if (evaluated.root.components.values.any { SceneComponentData.readPrefab(it).data is UiWidget })
            return asset.childProblem(target) == null
    }
    return (widget is UiContainer || target.hasEnabledComponent<UiSurface>()) &&
        (SceneAssetDrop.accepts(file) || file.texture())
}

internal fun dropUiAsset(state: SceneEditorState, target: SceneObject, file: HollowIdeFileDrag): Boolean {
    val image = file.texture()
    val asset = (if (image) SceneAssetDrop.assetPathReference(file.path) else SceneAssetDrop.assetReference(file))
        ?: return false
    val name = file.path.substringAfterLast('/').substringBeforeLast('.')
    when (val widget = target.componentOfType<UiWidget>(true)) {
        is UiImage -> state.ui.edits.change(target, widget.componentId, widget.edited {
            texture = asset
            provider = null
            setRefAddress("surface", null)
        })
        is UiSceneView -> return insertBranch(state, target, SceneAssetDrop.mountInsertion(file, target) ?: return false)
        else -> {
            if (file.path.endsWith(ScenePrefab.EXTENSION, true)) {
                val prefab = SceneAssetDrop.read(file.path) ?: return false
                val evaluated = ScenePrefabs.evaluate(prefab, side = target.scene.context.side)
                if (evaluated.root.components.values.any { SceneComponentData.readPrefab(it).data is UiWidget }) {
                    val edit = SceneAssetDrop.mountInsertion(file, target) ?: return false
                    return insertBranch(state, target, edit)
                }
            }
            return if (image) insertWidget(state, target, name, UiImage(asset), name)
            else insertWidget(state, target, name, UiSceneView(), name, SceneSource(asset))
        }
    }
    return true
}
