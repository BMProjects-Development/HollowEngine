package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import ru.hollowhorizon.hollowengine.client.ui.ide.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.EditorAssetRegistry
import ru.hollowhorizon.hollowengine.client.ui.px
import ru.hollowhorizon.hollowengine.client.ui.style.UiProps
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.client.ui.UiAlign as Alignment

internal fun SceneObject.isUiNode() = hasType<UiWidget>(true) || UiHierarchy.surfaceOf(this) != null

internal fun Any.isUiComponent() = this is ComponentConfig && type.factory != null ||
    hasComponentType<UiWidget>() || hasComponentType<UiWidgetModifier>() ||
    hasComponentType<UiSurface>() || hasComponentType<UiProjection>() || hasComponentType<UiMarker>()

/** Author defaults on the new branch so preview, save and undo have the same values. */
internal fun insertWidget(
    state: SceneEditorState, parent: SceneObject, name: String, widget: ComponentConfig, label: String,
    content: SceneSource? = null,
): Boolean {
    val type = widget.type.type
    val prefab = ScenePrefab.of(ops = buildList {
        val initial = when (type) {
            UiText::class -> widget.with("text", label)
            UiButton::class -> widget.with("label", label)
            else -> widget
        }
        add(initial.operation())
        if (content != null) add(PrefabOp.AddNode(name = "content", source = content.location))
        if (parent.hasType<UiSurface>() || parent.hasType<UiBox>()) {
            val align = SceneStyleModifiers.write(ComponentConfig.of<UiAlign>(), UiProps.AlignHorizontal, Alignment.CENTER)
            add(SceneStyleModifiers.write(align, UiProps.AlignVertical, Alignment.CENTER).operation())
        }
        if (UiSceneView::class.java.isAssignableFrom(type.java) || UiContainer::class.java.isAssignableFrom(type.java) ||
            type == UiImage::class) {
            val side = if (type == UiImage::class) 64 else 120
            val width = if (type == UiImage::class) side.px else 160.px
            val size = SceneStyleModifiers.write(ComponentConfig.of<UiSize>(), UiProps.Width, width)
            add(SceneStyleModifiers.write(size, UiProps.Height, side.px).operation())
        }
    })
    if (!insertBranch(state, parent, prefab.insertion(parent, name))) return false
    state.ui.switch(SurfaceMode.UI, (UiHierarchy.surfaceOf(parent) ?: state.root).address)
    return true
}

internal val uiImageExtensions get() = (EditorAssetRegistry.dotExtensionsOf("texture") + ".svg").distinct()

private fun HollowIdeFileDrag.texture() = !isDirectory &&
    uiImageExtensions.any { path.endsWith(it, true) }

private fun EvaluatedPrefab.hasWidgetRoot() = root.components.values.any { tag ->
    val type = SceneComponentData.typeOf(tag) ?: return@any false
    UiWidget::class.java.isAssignableFrom(type.type.java)
}

internal fun canDropSceneAsset(target: SceneObject, file: HollowIdeFileDrag): Boolean {
    if (!target.isUiNode()) return SceneAssetDrop.accepts(file, target)
    if (target.hasType<UiImage>(true)) return file.texture()
    if (target.hasType<UiSceneView>(true)) return SceneAssetDrop.accepts(file, target)
    if (file.path.endsWith(ScenePrefab.EXTENSION, true)) {
        val id = SceneAssetDrop.assetReference(file) ?: return false
        val asset = ScenePrefabs.get(id, target.scene.context.side) ?: return false
        if (asset.ownerType != PrefabOwner.OBJECT) return false
        val evaluated = ScenePrefabs.evaluate(asset, side = target.scene.context.side)
        if (evaluated.hasWidgetRoot())
            return asset.childProblem(target) == null
    }
    return (target.hasType<UiContainer>(true) || target.hasType<UiSurface>()) &&
        (SceneAssetDrop.accepts(file) || file.texture())
}

internal fun dropUiAsset(state: SceneEditorState, target: SceneObject, file: HollowIdeFileDrag): Boolean {
    val image = file.texture()
    val asset = (if (image) SceneAssetDrop.assetPathReference(file.path) else SceneAssetDrop.assetReference(file))
        ?: return false
    val name = file.path.substringAfterLast('/').substringBeforeLast('.')
    val widget = target.configEntry<UiImage>(true)
    when {
        widget != null -> state.ui.edits.change(target, widget.key, (widget.value as ComponentConfig)
            .with(UiImage::texture, asset).with(UiImage::provider, null).with("surface", null))
        target.hasType<UiSceneView>(true) -> return insertBranch(state, target, SceneAssetDrop.mountInsertion(file, target) ?: return false)
        else -> {
            if (file.path.endsWith(ScenePrefab.EXTENSION, true)) {
                val prefab = SceneAssetDrop.read(file.path) ?: return false
                val evaluated = ScenePrefabs.evaluate(prefab, side = target.scene.context.side)
                if (evaluated.hasWidgetRoot()) {
                    val edit = SceneAssetDrop.mountInsertion(file, target) ?: return false
                    return insertBranch(state, target, edit)
                }
            }
            return if (image) insertWidget(state, target, name, ComponentConfig.of<UiImage>().with("texture", asset), name)
            else insertWidget(state, target, name, ComponentConfig.of<UiSceneView>(), name, SceneSource(asset))
        }
    }
    return true
}
