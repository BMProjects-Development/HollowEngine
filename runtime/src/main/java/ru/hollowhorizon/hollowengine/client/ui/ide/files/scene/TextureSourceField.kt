package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.componentIcon
import ru.hollowhorizon.hollowengine.client.ui.ide.componentLabel
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.models.MaterialInstance
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.common.textures.declaredTextureOutputs
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import java.util.UUID
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

internal val LocalTextureConsumer = compositionLocalOf<UUID?> { null }

/** A volume instance remains a valid material reference but has no images to bake. */
private fun Any.samplerOutputs(): Set<String> {
    val outputs = declaredTextureOutputs()
    if (outputs.isEmpty() || !hasComponentType<MaterialInstance>()) return outputs
    val graph = materialSpecOrNull()?.let { ShaderMaterials.read(it.graph) }
    return if (graph?.hasVolume == true && !graph.hasSurface) emptySet() else outputs
}

internal fun SceneObject.samplerSources(root: SceneObject, consumer: UUID? = null): List<TextureSource.Output> = buildList {
    fun visit(candidate: SceneObject) {
        for ((id, component) in candidate.components) {
            val outputs = component.samplerOutputs()
            if (outputs.isEmpty()) continue
            val target = ComponentAddress(addressOf(candidate), id)
            if (SurfaceImages.problem(this@samplerSources, TextureSource.Output(target, outputs.first()), consumer) != null) continue
            for (output in outputs.sorted()) add(TextureSource.Output(target, output))
        }
        candidate.children.forEach(::visit)
    }
    visit(root)
}

internal fun SceneObject.localCameras(): List<SceneObject> = buildList {
    if (!hasType<UiSceneView>(true)) return@buildList
    fun visit(child: SceneObject) {
        if (child.spatialBoundary !== this@localCameras) return
        if (child.hasType<SceneCamera>(true)) add(child)
        child.children.forEach(::visit)
    }
    children.forEach(::visit)
}

@Composable
internal fun SceneComponentScope<UiSceneView>.CameraSource() {
    var open by remember(id) { mutableStateOf(false) }
    val address = current.refAddress("camera")
    val selected = address?.let(node::resolveAddress)?.takeIf {
        it.spatialBoundary === node && it.hasType<SceneCamera>(true)
    }
    val fallback = Lang.Hollowengine.Gui.SceneUi.INLINE_CAMERA.lang
    fun choose(next: SceneAddress?) {
        if (address != next) change(current.with("camera", next), null)
    }
    fun label(value: SceneAddress) = value.path.joinToString("/")
    val title = when {
        address == null -> fallback
        selected == null -> "${label(address)} (${Lang.Hollowengine.Gui.SceneUi.MISSING_TARGET.lang})"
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
internal fun ImageSourceField(
    root: SceneObject, node: SceneObject, id: UUID, image: ComponentConfig, change: (ComponentConfig) -> Unit,
) {
    AnimatedField(LocalAnimatedFields.current, "texture") {
        val current = image["provider"] as? TextureSource.Output ?: TextureSource.Asset((image["texture"] as? String).orEmpty())
        TextureSourceField(root, node, "texture-$id", Lang.Hollowengine.Gui.SceneUi.TEXTURE.lang,
            current, image["surface"] as? SceneAddress, uiImageExtensions) { source ->
            change(image.with("provider", source as? TextureSource.Output)
                .with("texture", (source as? TextureSource.Asset)?.location.orEmpty()).with("surface", null))
        }
    }
}

@Composable
internal fun TextureSourceField(
    state: SceneEditorState, node: SceneObject, id: String, label: String, source: TextureSource?,
    legacy: SceneAddress? = null, extensions: List<String>, field: String, set: (TextureSource) -> Unit,
) {
    AnimatedField(LocalAnimatedFields.current, field) {
        TextureSourceField(state.root, node, id, label, source, legacy, extensions, set = set)
    }
}

@Composable
internal fun TextureSourceField(
    root: SceneObject, node: SceneObject, id: String, label: String, source: TextureSource?,
    legacy: SceneAddress? = null, extensions: List<String>, presets: Boolean = false, set: (TextureSource) -> Unit,
) {
    FieldLabel(label, null)
    TextureSourcePicker(root, node, id, label, source, legacy, extensions, presets, set)
}

internal fun TextureSource.hint(): String = when (this) {
    is TextureSource.Asset -> location
    is TextureSource.Output -> (target.node.path + output).joinToString("/")
}

@Composable
internal fun InspectorTextureSource(
    id: String, label: String, source: TextureSource?, extensions: List<String>,
    presets: Boolean = false, set: (TextureSource) -> Unit,
) {
    val node = LocalInspectorSceneOwner.current as? SceneObject
    val root = node?.let(SceneAddressPicker::sceneRootOf)
    TextureSourcePicker(root, node, id, label, source, null, extensions, presets, set)
}

@Composable
private fun TextureSourcePicker(
    root: SceneObject?, node: SceneObject?, id: String, label: String, source: TextureSource?,
    legacy: SceneAddress?, extensions: List<String>, presets: Boolean, set: (TextureSource) -> Unit,
) {
    var open by remember(id) { mutableStateOf(false) }
    val output = source as? TextureSource.Output
    val search = Lang.Hollowengine.Gui.SceneUi.TEXTURE_SEARCH.lang
    val consumer = LocalTextureConsumer.current
    fun SceneAddress.label() = path.joinToString("/").ifBlank { node?.resolveAddress(this)?.name ?: root?.name.orEmpty() }
    fun TextureSource.Output.component() = node?.let { target.resolveComponent(it) }
        ?.takeIf { this.output in it.declaredTextureOutputs() }
    fun TextureSource.Output.title(provider: Any?): String {
        val name = target.node.label()
        if (provider == null) return "$name (${Lang.Hollowengine.Gui.SceneUi.MISSING_TARGET.lang})"
        val kind = componentLabel(provider)
        val siblings = node?.resolveAddress(target.node)?.components.orEmpty()
        val similar = siblings.filterValues {
            it.componentClass == provider.componentClass && componentLabel(it) == kind
        }.keys
        val title = if (similar.size > 1) "$kind ${similar.indexOf(target.id) + 1}" else kind
        val suffix = if (provider.declaredTextureOutputs().size == 1) title else "$title / ${this.output}"
        return "$name / $suffix"
    }
    val asset = output == null && legacy == null
    val items = if (!open) emptyList() else buildList {
        add(UiDropdownItem(Lang.Hollowengine.Gui.SceneUi.TEXTURE_FILE.lang, mark = UiMenuParts.radio(asset)) {
            if (!asset) set(TextureSource.Asset(""))
        })
        if (root == null || node == null) return@buildList
        val choices = node.samplerSources(root, consumer)
        for (choice in choices) {
            val active = choice == output || legacy != null && choice.target.node == legacy
            val name = choice.title(choice.component())
            add(UiDropdownItem(name, mark = UiMenuParts.radio(active), searchText = "$name ${choice.output}") {
                if (!active) set(choice)
            })
        }
        if (choices.isEmpty()) add(UiDropdownItem(Lang.Hollowengine.Gui.SceneUi.TEXTURE_EMPTY.lang, enabled = false))
    }
    if (!asset) {
        val component = output?.component()
        Column(modifier = Modifier.size(100.percent)) {
            UiDropdown("source-$id", output?.title(component) ?: legacy?.label().orEmpty(), open, { open = it }, items,
                icon = component?.let { componentIcon(it) }, tags = listOf("texture-source"), search = search)
            if (component != null) {
                if (component.samplerOutputs().isEmpty()) Hint(Lang.Hollowengine.Gui.Shadergraph.REQUIRES_SURFACE.lang)
                else ComponentAvailabilityHint(component)
            }
        }
        return
    }
    val path = (source as? TextureSource.Asset)?.location.orEmpty()
    fun select(next: String) = set(TextureSource.Asset(next))
    AssetPathField(path, label, id, { it.assets(extensions) }, exists = textureValidator(path, presets),
        placeholder = Lang.Hollowengine.Gui.MaterialRef.NO_TEXTURE.lang, previewTexture = true,
        picker = {
            AssetPickerButton(extensions, path, label, ::select)
            if (node != null) {
                var anchor by remember(id) { mutableStateOf(UiRect.Zero) }
                InspectorIconButton(Assets.Hollowengine.Textures.Gui.Icons.LAYERS_ID, Lang.Hollowengine.Gui.SceneUi.TEXTURE_FROM_SCENE.lang,
                    "source-$id", Modifier.onPlaced { anchor = it }, active = open) { open = !open }
                if (open) ContextMenu("sources-$id", anchor, items, search = search, onExpandedChange = { open = it })
            }
        }, onChange = ::select)
}
