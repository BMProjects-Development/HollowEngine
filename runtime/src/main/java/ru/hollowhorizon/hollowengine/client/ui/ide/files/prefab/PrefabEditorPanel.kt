package ru.hollowhorizon.hollowengine.client.ui.ide.files.prefab

import androidx.compose.runtime.*
import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.rig.rigText
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorTarget
import ru.hollowhorizon.hollowengine.client.ui.inspector.PublishInspector
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiTreeItem
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.*
import java.util.UUID

@Composable
internal fun PrefabEditorPanel(file: HollowIdeOpenFile) {
    val document = file.document as HollowIdePrefabDocument
    document.error?.let {
        Text("hollowengine.gui.ide.objects.prefab_read_failed".lang(it))
        return
    }
    val revision = document.revision
    val title = file.path.substringAfterLast('/').substringBeforeLast('.')
    val source = "prefab-${file.path}"
    val state = remember(document, document.root) { PrefabEditorState(document) }
    val target = state.target(source, title)
    PublishScene(source, target.items) { target }
    PublishInspector(source, Triple(state.selected, revision, document.root)) { state.inspector() }
    val modified = document.isModified
    LaunchedEffect(modified) { file.updateDirty(modified) }
    PrefabPreviewPanel(document.root, source)
}

private class PrefabEditorState(private val document: HollowIdePrefabDocument) {
    private data class Row(val owner: SceneObject, val component: UUID? = null)
    private val expanded = mutableStateSetOf<String>()
    var selected by mutableStateOf<String?>(null)
        private set
    private val rows = HashMap<String, Row>()

    fun target(source: String, title: String): SceneTarget {
        rows.clear()
        val items = buildList { append(document.root, title, 0) }
        return SceneTarget(
            source, items, { selected = it }, { if (!expanded.add(it)) expanded.remove(it) },
            menu = { id -> menu(id?.let(rows::get) ?: Row(document.root)) },
            onKey = { input -> !input.repeat && HollowKeys.DELETE.matches(input) && selected?.let(rows::get)?.let(::remove) == true },
            onMove = { dragged, destination -> move(dragged, destination) },
            canMove = { dragged, destination -> moveTarget(dragged, destination) != null },
            onAssetDrop = ::dropAsset,
            canDropAsset = { id, file -> SceneAssetDrop.accepts(file) && rows[id]?.let { it.component == null } == true },
            history = document.history,
        )
    }

    private fun dropAsset(id: String, file: HollowIdeFileDrag): Boolean {
        val node = rows[id]?.takeIf { it.component == null }?.owner ?: return false
        val edit = SceneAssetDrop.insertion(file, node) ?: return false
        if (!document.edit(edit)) return false
        expanded.add(node.address.toString())
        selected = SceneAddress(edit.id).toString()
        return true
    }

    private fun MutableList<UiTreeItem<Any?>>.append(node: SceneObject, name: String, depth: Int) {
        val id = node.address.toString()
        val open = depth == 0 || id in expanded
        rows[id] = Row(node)
        add(UiTreeItem(id, name, depth, null, PartIcons.BONE, node.children.isNotEmpty() || node.components.isNotEmpty(), open, selected == id))
        if (open) {
            for ((component, value) in node.components) {
                val part = "$id/$component"
                rows[part] = Row(node, component)
                add(UiTreeItem(part, componentLabel(value), depth + 1, null, componentIcon(value), selected = selected == part))
            }
            node.children.forEach { append(it, it.name, depth + 1) }
        }
    }

    fun inspector(): InspectorTarget? {
        val row = selected?.let(rows::get) ?: return null
        val node = row.owner
        val id = row.component
        if (id != null) {
            return sceneComponentInspector("$selected", document.history, { document.revision; node.component(id) }) { value ->
                val data = SceneComponentData.encode(value, node.componentEnabled(id))
                if (data != null) document.edit(SceneEdit.Component(node.address, id, node.editComponentData(id, false), data), "$selected/value")
            }
        }
        if (node === document.root) return null
        return sceneNodeInspector("$selected", node, document.history, observe = { document.revision }) { edit, mergeKey ->
            document.edit(edit, mergeKey)
        }
    }

    private fun menu(row: Row): List<UiDropdownItem> {
        val node = row.owner
        return buildList {
            if (row.component == null) {
                add(UiDropdownItem("hollowengine.gui.ide.objects.add_node".lang, mark = UiMenuParts.icon(PartIcons.ADD)) {
                    val name = generateSequence(1) { it + 1 }.map { "node_$it" }.first { name -> node.children.none { it.name == name } }
                    val id = UUID.randomUUID()
                    val data = CompoundTag().apply { putString("name", name); putBoolean("enabled", true) }
                    if (document.edit(SceneEdit.Branch(node.address, id, null, data))) {
                        expanded.add(node.address.toString())
                        selected = SceneAddress(id).toString()
                    }
                })
                val types = sceneComponentChoices(node, syncOnly = false)
                if (types.isNotEmpty()) add(UiDropdownItem(rigText("attach"), children = types.map { value ->
                    UiDropdownItem(componentLabel(value), mark = UiMenuParts.icon(componentIcon(value))) {
                        val id = UUID.randomUUID()
                        val data = SceneComponentData.encode(value, enabled = true) ?: return@UiDropdownItem
                        if (document.edit(SceneEdit.Component(node.address, id, null, data))) {
                            expanded.add(node.address.toString())
                            selected = "${node.address}/$id"
                        }
                    }
                }))
                if (node !== document.root) {
                    add(sceneNodeActivityItem(node) { document.edit(it) })
                }
            }
            if (row.component != null || node !== document.root && node.createdId != null) {
                add(UiDropdownItem(if (row.component == null) "hollowengine.gui.ide.objects.remove_node".lang else rigText("remove_attachment"), mark = UiMenuParts.icon(PartIcons.REMOVE)) {
                    this@PrefabEditorState.remove(row)
                })
            }
        }
    }

    private fun remove(row: Row): Boolean {
        val node = row.owner
        val component = row.component
        val edit = if (component != null) SceneEdit.Component(node.address, component, node.editComponentData(component, false), null)
        else SceneEdit.Branch(node.parent?.address ?: return false, node.createdId ?: return false, node.editBranchData(false), null)
        if (!document.edit(edit)) return false
        selected = null
        return true
    }

    private fun moveTarget(dragged: String, destination: String): Pair<SceneObject, SceneObject>? {
        val node = rows[dragged]?.takeIf { it.component == null }?.owner?.takeIf { it.createdId != null && it.parent != null } ?: return null
        val parent = rows[destination]?.takeIf { it.component == null }?.owner ?: return null
        if (generateSequence(parent) { it.parent }.any { it === node } || parent.children.any { !it.isModelMount && it.name == node.name }) return null
        return node to parent
    }

    private fun move(dragged: String, destination: String): Boolean {
        val (node, parent) = moveTarget(dragged, destination) ?: return false
        if (!document.edit(SceneEdit.Move(node.address, node.parent?.address ?: return false, parent.address))) return false
        expanded.add(parent.address.toString())
        return true
    }
}
