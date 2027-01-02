package ru.hollowhorizon.hollowengine.client.ui.ide.files.animator

import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.ui.ide.SceneTarget
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeAnimatorDocument
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiKeyInput
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiTreeItem
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

private const val LayerIcon = Assets.Hollowengine.Textures.Gui.Icons.LAYERS_ID
private const val StateIcon = Assets.Hollowengine.Textures.Gui.Icons.STATE_ID
private const val AnyStateIcon = Assets.Hollowengine.Textures.Gui.Icons.ANY_STATE_ID

/** Tree row ids: a layer, and a state under it, which is only unique together with its layer. */
private const val LayerRow = "layer:"
private const val StateRow = "state:"

private fun layerRow(layerId: String) = LayerRow + layerId
private fun stateRow(layerId: String, stateId: String) = "$StateRow$layerId/$stateId"

/** The row a tree id stands for, as the selection it makes. */
private fun selectionOf(row: String): AnimatorSelection? = when {
    row.startsWith(LayerRow) -> AnimatorSelection.Layer(row.removePrefix(LayerRow))
    row.startsWith(StateRow) -> row.removePrefix(StateRow).split('/', limit = 2).takeIf { it.size == 2 }
        ?.let { (layer, state) -> AnimatorSelection.State(layer, state) }

    else -> null
}

internal fun animatorSceneTarget(
    document: HollowIdeAnimatorDocument,
    selection: AnimatorSelection,
    expanded: Collection<String>,
    onToggleLayer: (String) -> Unit,
    onSelect: (AnimatorSelection) -> Unit,
) = SceneTarget(
    id = "animator-layers",
    history = document.history,
    items = buildList {
        document.animator.layers.forEach { layer ->
            val controller = document.animator.controller(layer.id)
            val states = controller?.states?.map { it.id }.orEmpty() + listOfNotNull(ANY_STATE.takeIf {
                document.animator.nodeAt(
                    layer.id,
                    ANY_STATE
                ) != null
            })
            add(
                UiTreeItem(
                    id = layerRow(layer.id),
                    label = "${layer.id} (${layer.kindName()})",
                    depth = 0,
                    payload = layer,
                    icon = LayerIcon,
                    hasChildren = states.isNotEmpty(),
                    expanded = layer.id in expanded,
                    selected = selection == AnimatorSelection.Layer(layer.id),
                )
            )
            if (layer.id !in expanded) return@forEach
            states.forEach { stateId ->
                add(
                    UiTreeItem(
                        id = stateRow(layer.id, stateId),
                        label = if (stateId == ANY_STATE) Lang.Hollowengine.Gui.AnimatorEditor.ANY_STATE_NODE.lang else stateId,
                        depth = 1,
                        payload = null,
                        icon = if (stateId == ANY_STATE) AnyStateIcon else StateIcon,
                        selected = selection == AnimatorSelection.State(layer.id, stateId),
                    )
                )
            }
        }
    },
    onSelect = { row -> onSelect(row?.let(::selectionOf) ?: AnimatorSelection.None) },
    onToggle = { row -> if (row.startsWith(LayerRow)) onToggleLayer(row.removePrefix(LayerRow)) },
    hint = Lang.Hollowengine.Gui.AnimatorEditor.NO_LAYERS.lang.takeIf { document.animator.layers.isEmpty() },
    menu = { row -> sceneMenu(document, row?.let(::selectionOf), onSelect) },
    onKey = { input -> handleSceneKey(document, selection, onSelect, input) },
)

/** What a right click offers: adding a layer anywhere, and what can be done to the row under it. */
private fun sceneMenu(
    document: HollowIdeAnimatorDocument,
    target: AnimatorSelection?,
    onSelect: (AnimatorSelection) -> Unit,
): List<UiDropdownItem> {
    val addLayer = UiDropdownItem(
        Lang.Hollowengine.Gui.AnimatorEditor.ADD_LAYER.lang,
        children = AnimatorLayerTypes.all.mapNotNull { type ->
            val createDefault = type.createDefault ?: return@mapNotNull null
            UiDropdownItem(type.title()) {
                val id = freeLayerId(document.animator, type.id.substringAfterLast('/'))
                document.edit { it.withLayer(createDefault().withCommon(id = id)) }
                onSelect(AnimatorSelection.Layer(id))
            }
        },
    )
    return when (target) {
        is AnimatorSelection.Layer -> buildList {
            add(addLayer)
            document.animator.controller(target.layerId)?.let { controller ->
                addAll(addStateItems(document, target.layerId, controller, GraphPoint(), onSelect))
            }
            add(UiDropdownItem(Lang.Hollowengine.Gui.AnimatorEditor.DELETE_LAYER.lang, separatorBefore = true) {
                document.edit { it.withoutLayer(target.layerId) }
                onSelect(AnimatorSelection.None)
            })
        }

        is AnimatorSelection.State -> stateMenu(document, target.layerId, target.stateId, onSelect)
        else -> listOf(addLayer)
    }
}

private fun handleSceneKey(
    document: HollowIdeAnimatorDocument,
    selection: AnimatorSelection,
    onSelect: (AnimatorSelection) -> Unit,
    input: UiKeyInput,
): Boolean {
    if (!HollowKeys.DELETE.matches(input)) return false
    when (selection) {
        is AnimatorSelection.Layer -> {
            document.edit { it.withoutLayer(selection.layerId) }
            onSelect(AnimatorSelection.None)
        }

        is AnimatorSelection.State -> {
            document.edit {
                if (selection.stateId == ANY_STATE) it.withoutAnyState(selection.layerId)
                else it.withoutState(selection.layerId, selection.stateId)
            }
            onSelect(AnimatorSelection.Layer(selection.layerId))
        }

        else -> return false
    }
    return true
}
