package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderTarget
import ru.hollowhorizon.hollowengine.client.ui.entity.ComponentEditors
import ru.hollowhorizon.hollowengine.client.ui.ide.materialInstanceName
import ru.hollowhorizon.hollowengine.client.ui.inspector.FieldLabel
import ru.hollowhorizon.hollowengine.client.ui.inspector.MaterialSpecEditor
import ru.hollowhorizon.hollowengine.client.ui.inspector.materialDefaults
import ru.hollowhorizon.hollowengine.client.ui.inspector.materialSpecOrNull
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
    }
    register(Mesh::class) {
        Fields(exclude = setOf(Mesh::material.name))
        val ref = current[Mesh::material]
        fun select(next: MaterialRef) = change(current.with(Mesh::material, next), null)
        FieldLabel("hollowengine.gui.material_ref.material".lang, null)
        MaterialReferencePicker(id.toString(), node, state.root, ref, ::select)
        if (ref is MaterialRef.Inline) SurfaceFields(ref.material, "material.material") {
            change(current.with(Mesh::material, MaterialRef.Inline(it)))
        }
    }
}

private fun ComponentAddress.label(from: SceneObject): String {
    val name = resolveComponent(from)?.materialInstanceName() ?: return surfaceText("missing_target")
    val path = node.path.joinToString("/").ifBlank { from.enclosingSourceRoot().name }
    return listOf(path, name.ifBlank { "hollowengine.gui.material_ref.instance".lang }).joinToString(" / ")
}

internal fun SceneObject.materialTargets(root: SceneObject): List<ComponentAddress> = buildList {
    fun visit(other: SceneObject) {
        if (other.spatialBoundary === this@materialTargets.spatialBoundary) {
            for ((id, value) in other.components) {
                if (value.hasComponentType<MaterialInstance>()) add(ComponentAddress(addressOf(other), id))
            }
        }
        other.children.forEach(::visit)
    }
    visit(root)
}

@Composable
internal fun MaterialReferencePicker(
    id: String, node: SceneObject?, root: SceneObject?, ref: MaterialRef, select: (MaterialRef) -> Unit,
) {
    var open by remember(id) { mutableStateOf(false) }
    fun title(value: MaterialRef) = when (value) {
        MaterialRef.Default -> "hollowengine.gui.material_ref.default".lang
        is MaterialRef.Inline -> "hollowengine.gui.material_ref.inline".lang
        is MaterialRef.Resource -> "hollowengine.gui.material_ref.resource".lang
        is MaterialRef.Instance -> node?.let { value.target.label(it) } ?: surfaceText("missing_target")
    }
    val items = if (!open) emptyList() else buildList {
        fun choice(value: MaterialRef, selected: Boolean, label: String = title(value)) {
            add(UiDropdownItem(label, mark = UiMenuParts.radio(selected)) { if (!selected) select(value) })
        }
        choice(MaterialRef.Default, ref == MaterialRef.Default)
        val graph = when (ref) {
            is MaterialRef.Inline -> ref.material.graph
            is MaterialRef.Resource -> ref.id
            else -> DEFAULT_MODEL_MATERIAL
        }
        choice(MaterialRef.Resource(graph), ref is MaterialRef.Resource)
        choice(MaterialRef.Inline(MaterialSpec(graph)), ref is MaterialRef.Inline)
        if (node == null || root == null) return@buildList
        val names = node.materialTargets(root).associateWith { it.label(node) }
        val count = names.values.groupingBy { it }.eachCount()
        for ((target, name) in names) {
            val value = MaterialRef.Instance(target)
            val label = if (count.getValue(name) > 1) "$name (${target.id.toString().take(8)})" else name
            choice(value, ref == value, label)
        }
    }
    UiDropdown("material-ref-$id", title(ref), open, { open = it }, items, tags = listOf("texture-source"))
    if (ref is MaterialRef.Resource) GraphPicker(id, ref.id, ShaderTarget.SURFACE) { select(MaterialRef.Resource(it)) }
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
private fun SceneComponentScope<*>.SurfaceFields(value: MaterialSpec, prefix: String, edit: (MaterialSpec) -> Unit) {
    MaterialSpecEditor(
        id.toString(), value, materialDefaults(node, id), prefix,
        tracks = state.materialTracks(node, id, prefix),
        sampled = state.sampledMaterialComponent(node, id)?.materialSpecOrNull(), edit = edit,
    )
}
