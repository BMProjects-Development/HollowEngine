package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderTarget
import ru.hollowhorizon.hollowengine.client.ui.entity.ComponentEditors
import ru.hollowhorizon.hollowengine.client.ui.ide.materialInstanceName
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterEffect.Shader
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.textures.TextureSource

internal fun ComponentEditors.registerMaterialEditors() {
    register(MaterialInstance::class) {
        Fields(exclude = setOf(MaterialInstance::material.name))
        SurfaceFields(current[MaterialInstance::material], "material") { next ->
            change(current.with(MaterialInstance::material, next))
        }
        MeshAssignments()
    }
    register(Mesh::class) {
        Fields(exclude = setOf(Mesh::material.name, Mesh::layers.name))
        val ref = current[Mesh::material]
        fun select(next: MaterialRef) = change(current.with(Mesh::material, next), null)
        FieldLabel("hollowengine.gui.material_ref.material".lang, null)
        MaterialReferencePicker(id.toString(), node, state.root, ref, select = ::select)
        if (ref is MaterialRef.Inline) SurfaceFields(ref.material, "material.material") {
            change(current.with(Mesh::material, MaterialRef.Inline(it)))
        }
        MaterialLayers()
    }
}

private fun ComponentAddress.label(from: SceneObject): String {
    val name = resolveComponent(from)?.materialInstanceName() ?: return surfaceText("missing_target")
    val path = node.path.joinToString("/").ifBlank { from.enclosingSourceRoot().name }
    return listOf(path, name.ifBlank { "hollowengine.gui.material_ref.instance".lang }).joinToString(" / ")
}

internal fun SceneObject.materialTargets(root: SceneObject): List<ComponentAddress> =
    componentTargets(root) { it.hasComponentType<MaterialInstance>() }

internal fun SceneObject.componentTargets(root: SceneObject, accepts: (Any) -> Boolean): List<ComponentAddress> = buildList {
    fun visit(other: SceneObject) {
        if (other.spatialBoundary === this@componentTargets.spatialBoundary) {
            for ((id, value) in other.components) {
                if (accepts(value)) add(ComponentAddress(addressOf(other), id))
            }
        }
        other.children.forEach(::visit)
    }
    visit(root)
}

private fun SceneObject?.refTitle(value: MaterialRef) = when (value) {
    MaterialRef.Default -> "hollowengine.gui.material_ref.default".lang
    is MaterialRef.Inline -> "hollowengine.gui.material_ref.inline".lang
    is MaterialRef.Resource -> "hollowengine.gui.material_ref.resource".lang
    is MaterialRef.Instance -> this?.let { value.target.label(it) } ?: surfaceText("missing_target")
}

@Composable
internal fun MaterialReferencePicker(
    id: String, node: SceneObject?, root: SceneObject?, ref: MaterialRef,
    target: MaterialEditorTarget = MaterialEditorTarget.MESH, select: (MaterialRef) -> Unit,
) {
    ReferenceMenu("material-ref-$id", node, root, ref, target, select)
    if (ref is MaterialRef.Resource) GraphPicker(id, ref.id, ShaderTarget.SURFACE, compatible = target::accepts) {
        select(MaterialRef.Resource(it))
    }
}

@Composable
private fun ReferenceMenu(
    id: String, node: SceneObject?, root: SceneObject?, ref: MaterialRef?,
    target: MaterialEditorTarget = MaterialEditorTarget.MESH, select: (MaterialRef) -> Unit,
) {
    var open by remember(id) { mutableStateOf(false) }
    val items = if (!open) emptyList() else buildList {
        fun choice(value: MaterialRef, selected: Boolean, label: String = node.refTitle(value)) {
            add(UiDropdownItem(label, mark = UiMenuParts.radio(selected)) { if (!selected) select(value) })
        }
        choice(MaterialRef.Default, ref == MaterialRef.Default)
        val graph = when (ref) {
            is MaterialRef.Inline -> ref.material.graph
            is MaterialRef.Resource -> ref.id
            else -> if (target == MaterialEditorTarget.VOLUME) DEFAULT_BEAM_MATERIAL else DEFAULT_MODEL_MATERIAL
        }
        choice(MaterialRef.Resource(graph), ref is MaterialRef.Resource)
        choice(MaterialRef.Inline(MaterialSpec(graph)), ref is MaterialRef.Inline)
        if (node == null || root == null) return@buildList
        val names = node.materialTargets(root).filter { address ->
            val spec = address.resolveComponent(node)?.materialSpecOrNull()
            val definition = spec?.let { ShaderMaterials.read(it.graph) }
            definition == null || target.accepts(definition)
        }.associateWith { it.label(node) }
        val count = names.values.groupingBy { it }.eachCount()
        for ((address, name) in names) {
            val value = MaterialRef.Instance(address)
            val label = if (count.getValue(name) > 1) "$name (${address.id.toString().take(8)})" else name
            choice(value, ref == value, label)
        }
    }
    val title = if (ref == null) "hollowengine.gui.scene_mesh.add_layer".lang else node.refTitle(ref)
    UiDropdown(id, title, open, { open = it }, items, icon = InspectorIcons.ADD.takeIf { ref == null },
        tags = listOf("texture-source"), search = InspectorLang.search)
}

@Composable
private fun SceneComponentScope<Mesh>.MaterialLayers() {
    val layers = current[Mesh::layers]
    val path = Mesh::layers.name
    fun set(next: List<MaterialRef>, merge: String? = null) = change(current.with(Mesh::layers, next), merge)
    FieldLabel("hollowengine.gui.scene_mesh.layers".lang, "hollowengine.gui.scene_mesh.layers_help".lang)
    for ((index, layer) in layers.withIndex()) key(index, layer::class) {
        val slot = "$id-layer-$index"
        var open by remember(slot) { mutableStateOf(true) }
        fun move(to: Int) = set(layers.toMutableList().apply { add(to, removeAt(index)) })
        fun replace(next: MaterialRef, merge: String? = null) = set(layers.toMutableList().apply { this[index] = next }, merge)
        CollapsibleSection("hollowengine.gui.scene_mesh.layer".lang(index + 1), open, slot, trailing = {
            if (index > 0) InspectorIconButton("hollowengine:textures/gui/icons/up.svg",
                "hollowengine.gui.keymap.action.general.move_up".lang, "$slot-up") { move(index - 1) }
            if (index < layers.lastIndex) InspectorIconButton("hollowengine:textures/gui/icons/down.svg",
                "hollowengine.gui.keymap.action.general.move_down".lang, "$slot-down") { move(index + 1) }
            InspectorIconButton(InspectorIcons.REMOVE, InspectorLang.remove, "$slot-remove") {
                set(layers.toMutableList().apply { removeAt(index) })
            }
        }, onToggle = { open = !open }) {
            MaterialReferencePicker(slot, node, state.root, layer) { replace(it) }
            if (layer is MaterialRef.Inline) SurfaceFields(layer.material, "$path.$index.material", index) {
                replace(MaterialRef.Inline(it), slot)
            }
        }
    }
    ReferenceMenu("add-layer-$id", node, state.root, null) { set(layers + it) }
}

/** Only the editor rows are shared with UI effects. Model state stays in the scene component. */
internal fun MaterialSpec.editorValues(): Shader {
    val assets = linkedMapOf<String, String>()
    val providers = linkedMapOf<String, TextureSource.Output>()
    for ((name, source) in textures) when (source) {
        is TextureSource.Asset -> assets[name] = source.location
        is TextureSource.Output -> providers[name] = source
    }
    return Shader(graph, arguments, vectors, assets, colors, providers = providers)
}

internal fun Shader.editorTextures(): Map<String, TextureSource> = buildMap {
    for ((key, location) in textures) put(key, TextureSource.Asset(location))
    putAll(providers)
}

@Composable
private fun SceneComponentScope<*>.SurfaceFields(
    value: MaterialSpec, prefix: String, layer: Int? = null, edit: (MaterialSpec) -> Unit,
) {
    MaterialSpecEditor(
        if (layer == null) id.toString() else "$id-layer-$layer", value, materialDefaults(node, id, layer), prefix,
        tracks = state.materialTracks(node, id, prefix),
        sampled = state.sampledMaterialComponent(node, id)?.materialSpecOrNull(layer), edit = edit,
    )
}
