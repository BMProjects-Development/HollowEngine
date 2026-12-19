package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxAssetRow
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import java.util.UUID
import ru.hollowhorizon.hollowengine.client.ui.inspector.AnimatedField
import ru.hollowhorizon.hollowengine.client.ui.inspector.LocalAnimatedFields
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.*

internal fun SceneObject.samplerSources(root: SceneObject): List<TextureSource.Output> = buildList {
    fun visit(candidate: SceneObject) {
        for (component in candidate.components.values) {
            if (component !is Component || component !is TextureProvider) continue
            if (component is UiSurface && SurfaceImages.cycle(this@samplerSources,
                    listOf(targetAddressOf(candidate))) != null) continue
            for (output in component.textureOutputs.sorted()) add(textureSource(component, output))
        }
        candidate.children.forEach(::visit)
    }
    visit(root)
}

internal fun SceneObject.localCameras(): List<SceneObject> = buildList {
    val scope = childScope as? UiSceneView ?: return@buildList
    fun visit(child: SceneObject) {
        if (child.spatialScope !== scope) return
        if (child.componentOfType<SceneCamera>(true) != null) add(child)
        child.children.forEach(::visit)
    }
    children.forEach(::visit)
}

@Composable
internal fun SceneComponentScope<UiSceneView>.CameraSource() {
    var open by remember(id) { mutableStateOf(false) }
    val address = current.refAddress("camera")
    val selected = address?.let(node::resolveAddress)?.takeIf {
        it.spatialScope === node.childScope && it.componentOfType<SceneCamera>(true) != null
    }
    val fallback = surfaceText("inline_camera")
    fun choose(next: SceneAddress?) {
        if (address != next) change(current.edited { setRefAddress("camera", next) }, null)
    }
    fun label(value: SceneAddress) = value.path.joinToString("/")
    val title = when {
        address == null -> fallback
        selected == null -> "${label(address)} (${surfaceText("missing_target")})"
        else -> label(address)
    }
    val items = if (!open) emptyList() else buildList {
        add(UiDropdownItem(fallback, mark = UiMenuParts.radio(address == null)) { choose(null) })
        for (camera in node.localCameras()) {
            val path = node.targetAddressOf(camera)
            add(UiDropdownItem(label(path), mark = UiMenuParts.radio(camera === selected)) { choose(path) })
        }
    }
    UiDropdown("camera-source-$id", title, open, { open = it }, items, tags = listOf("texture-source"))
}

@Composable
internal fun ImageSourceField(root: SceneObject, node: SceneObject, id: UUID, image: UiImage, change: (UiImage) -> Unit) {
    AnimatedField(LocalAnimatedFields.current, "texture") {
        TextureSourceField(root, node, "texture-$id", surfaceText("texture"),
            image.provider ?: TextureSource.Asset(image.texture), image.refAddress("surface"), uiImageExtensions) { source ->
            change(image.edited {
                provider = source as? TextureSource.Output
                texture = (source as? TextureSource.Asset)?.location.orEmpty()
                setRefAddress("surface", null)
            })
        }
    }
}

@Composable
internal fun TextureSourceField(
    state: SceneEditorState, node: SceneObject, id: String, label: String, source: TextureSource?,
    legacy: SceneAddress? = null, extensions: List<String>, field: String, set: (TextureSource) -> Unit,
) {
    AnimatedField(LocalAnimatedFields.current, field) {
        TextureSourceField(state.root, node, id, label, source, legacy, extensions, set)
    }
}

@Composable
internal fun TextureSourceField(
    root: SceneObject, node: SceneObject, id: String, label: String, source: TextureSource?,
    legacy: SceneAddress? = null, extensions: List<String>, set: (TextureSource) -> Unit,
) {
    var open by remember(id) { mutableStateOf(false) }
    val asset = surfaceText("texture")
    val output = source as? TextureSource.Output
    fun SceneAddress.label() = path.joinToString("/").ifBlank { root.name }
    fun TextureSource.Output.title(): String {
        val provider = resolve(node) ?: return "${target.node.label()} (${surfaceText("missing_target")})"
        val suffix = when {
            provider is UiSurface || provider is SceneCamera -> ""
            else -> " (${target.id.toString().take(8)}/${this.output})"
        }
        return target.node.label() + suffix
    }
    val items = if (!open) emptyList() else buildList {
        val file = output == null && legacy == null
        add(UiDropdownItem(asset, mark = UiMenuParts.radio(file)) {
            if (!file) set(source as? TextureSource.Asset ?: TextureSource.Asset(""))
        })
        for (choice in node.samplerSources(root)) {
            val active = choice == output || legacy != null && choice.target.node == legacy
            add(UiDropdownItem(choice.title(), mark = UiMenuParts.radio(active)) { set(choice) })
        }
    }
    UiDropdown("source-$id", output?.title() ?: legacy?.label() ?: asset, open, { open = it }, items,
        tags = listOf("texture-source"))
    if (output == null && legacy == null) {
        VfxAssetRow(label, (source as? TextureSource.Asset)?.location.orEmpty(), extensions, id = id) {
            set(TextureSource.Asset(it))
        }
    }
}
