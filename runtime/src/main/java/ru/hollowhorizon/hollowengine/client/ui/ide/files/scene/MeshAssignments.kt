package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorButton
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorIcons
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorLang
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.models.MaterialInstance
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scene.*
import java.util.UUID
import ru.hollowhorizon.hollowengine.generated.Lang

/** Rebase each link on its mesh, which may belong to another nested prefab. */
internal fun ComponentConfig.sharedLayer(mesh: SceneObject, owner: SceneObject, id: UUID): MaterialRef.Instance? {
    if (!isType<Mesh>() || !complete || mesh.spatialBoundary !== owner.spatialBoundary) return null
    fun uses(ref: MaterialRef) = ref is MaterialRef.Instance && ref.target.id == id &&
        mesh.resolveOwner(ref.target.node) === owner
    if (uses(this[Mesh::material]) || this[Mesh::layers].any(::uses)) return null
    return MaterialRef.Instance(ComponentAddress(mesh.addressOf(owner), id))
}

@Composable
internal fun SceneComponentScope<MaterialInstance>.MeshAssignments() {
    if (state.prefabDocument.readOnly) return
    var open by remember(node, id) { mutableStateOf(false) }
    var selected by remember(node, id, state.prefabDocument.targetsRevision) {
        mutableStateOf(emptySet<ComponentAddress>())
    }
    val items = if (!open) emptyList() else buildList {
        val targets = node.componentTargets(state.root) { it.hasComponentType<Mesh>() }
        val counts = targets.groupingBy { it.node }.eachCount()
        for (target in targets) {
            val mesh = node.resolveOwner(target.node) as? SceneObject ?: continue
            val config = state.config(mesh, target.id) ?: continue
            val available = config.sharedLayer(mesh, node, id) != null
            val path = mesh.address.path.joinToString("/").ifBlank { mesh.name }
            val name = if (counts.getValue(target.node) > 1) "$path (${target.id.toString().take(8)})" else path
            add(UiDropdownItem(name, enabled = available, closeOnClick = false,
                mark = UiMenuParts.check(!available || target in selected)) {
                selected = if (target in selected) selected - target else selected + target
            })
        }
        if (isEmpty()) add(UiDropdownItem(InspectorLang.nothingFound, enabled = false))
    }
    UiDropdown("material-meshes-$id", Lang.Hollowengine.Gui.SceneMesh.CHOOSE_MESHES.lang, open, { open = it },
        items, icon = InspectorIcons.OPEN, tags = listOf("texture-source"), search = InspectorLang.search)
    if (selected.isEmpty()) return
    InspectorButton(Lang.Hollowengine.Gui.SceneMesh.APPLY_LAYER.lang(selected.size), InspectorIcons.ADD, "material-apply-$id") {
        state.prefabDocument.history.transaction {
            state.prefabDocument.batch {
                for (target in selected) {
                    val mesh = node.resolveOwner(target.node) as? SceneObject ?: continue
                    val config = state.config(mesh, target.id) ?: continue
                    val layer = config.sharedLayer(mesh, node, id) ?: continue
                    state.ui.edits.change(mesh, target.id, config.with(Mesh::layers, config[Mesh::layers] + layer), null)
                }
            }
        }
        selected = emptySet()
    }
}
