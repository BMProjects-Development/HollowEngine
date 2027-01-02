package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.*
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.history.UndoHistory
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

/**
 * A hierarchy, that scene window shows.
 */
class SceneTarget(
    val id: String,
    val items: List<UiTreeItem<Any?>>,
    /** `null` when the selection is dropped. */
    val onSelect: (String?) -> Unit,
    val onToggle: (String) -> Unit,
    /** A line under the tree, for a hierarchy that has nothing in it yet. */
    val hint: String? = null,
    /** What a right click offers on the item with this id, or on the empty space under the rows (null). */
    val menu: ((String?) -> List<UiDropdownItem>)? = null,
    /** Keys pressed while the tree has focus, after the window's own; true when one was handled. */
    val onKey: ((UiKeyInput) -> Boolean)? = null,
    /** Puts the dragged item under the one it was dropped on; null when the hierarchy cannot be rearranged. */
    val onMove: ((dragged: String, target: String) -> Boolean)? = null,
    val canMove: (dragged: String, target: String) -> Boolean = { _, _ -> true },
    val onIconClick: ((String) -> Unit)? = null,
    /** The rows matching a search, ancestors included; null when the hierarchy cannot be searched. */
    val search: ((String) -> List<UiTreeItem<Any?>>)? = null,
    /** Controls over the tree, like what part of the hierarchy it shows. */
    val toolbar: (@Composable () -> Unit)? = null,
    /** Where edits made through this hierarchy go back, for keys and history window. */
    val history: UndoHistory? = null,
    val onAssetDrop: ((target: String, file: HollowIdeFileDrag) -> Boolean)? = null,
    val canDropAsset: (target: String, file: HollowIdeFileDrag) -> Boolean = { _, _ -> false },
    val rowTail: (@Composable (UiTreeItem<Any?>) -> Unit)? = null,
    val addMenu: (() -> List<UiDropdownItem>)? = null,
    val readOnly: Boolean = false,
)

/**
 * Whose hierarchy the scene window shows. Last publisher wins, like the inspector.
 */
object IdeScenes {
    var current: SceneTarget? by mutableStateOf(null)
        private set

    private var owner: String? = null

    fun publish(source: String, target: SceneTarget?) {
        if (target == null) {
            release(source)
            return
        }
        owner = source
        current = target
    }

    fun release(source: String) {
        if (owner != source) return
        owner = null
        current = null
    }
}

/**
 * Keeps [target] in the scene window for as long as this editor is composed.
 *
 * Unlike the inspector, the tree itself changes as the file is edited, so [key] normally carries the
 * revision of whatever is being shown.
 */
@Composable
fun PublishScene(source: String, key: Any?, target: () -> SceneTarget?) {
    LaunchedEffect(source, key) { IdeScenes.publish(source, target()) }
    DisposableEffect(source) { onDispose { IdeScenes.release(source) } }
}

/** The search of each hierarchy, shared by the window's header, which opens it, and its tree, which shows it. */
private object SceneFilters {
    private val filters = HashMap<String, UiTreeFilterState>()

    fun of(sceneId: String): UiTreeFilterState =
        filters.getOrPut(sceneId) { UiTreeFilterState("scene-filter-$sceneId") }
}

/** What the scene window keeps in its header for the hierarchy it shows: that hierarchy's controls and the search. */
@Composable
internal fun SceneHeaderActions() {
    val published = IdeScenes.current
    val sceneId: String
    val toolbar: (@Composable () -> Unit)?
    val searchable: Boolean
    when {
        published != null -> {
            sceneId = published.id
            toolbar = published.toolbar
            searchable = published.search != null
        }

        WorldObjectScene.isAvailable() -> {
            sceneId = WorldObjectScene.SCENE_ID
            toolbar = WorldObjectScene.toolbar
            searchable = true
        }

        else -> return
    }
    PanelActions {
        published?.addMenu?.let { provideAddMenu ->
            var addOpen by remember(sceneId) { mutableStateOf(false) }
            var addAnchor by remember { mutableStateOf(UiRect.Zero) }
            Box(modifier = Modifier.onPlaced { addAnchor = it }) {
                PanelActionButton(
                    id = "scene-add-button",
                    icon = PartIcons.ADD,
                    tooltip = Lang.Hollowengine.Gui.Ide.Objects.ADD_TO_SCENE.lang,
                    active = addOpen,
                ) { addOpen = !addOpen }
            }
            if (addOpen) {
                ContextMenu(
                    id = "scene-add-menu",
                    anchorBounds = addAnchor,
                    items = provideAddMenu(),
                    search = Lang.Hollowengine.Gui.Ide.Objects.SEARCH_ADD.lang,
                    onExpandedChange = { if (!it) addOpen = false },
                )
            }
        }
        toolbar?.invoke()
        if (searchable) {
            val filter = SceneFilters.of(sceneId)
            PanelActionButton(
                id = "scene-search-button",
                icon = SceneSearchIcon,
                tooltip = HollowKeys.FIND.hint(Lang.Hollowengine.Gui.Ide.Windows.SCENE_SEARCH.lang),
                active = filter.expanded,
            ) {
                if (filter.expanded) filter.close() else filter.open()
            }
        }
    }
}

/** Search expands matching paths independently of the hierarchy's regular expansion state. */
internal fun List<UiTreeItem<Any?>>.collapseSearchBranches(collapsed: Set<String>): List<UiTreeItem<Any?>> {
    if (collapsed.isEmpty()) return this
    return buildList {
        var hiddenBelow = Int.MAX_VALUE
        for (row in this@collapseSearchBranches) {
            if (row.depth > hiddenBelow) continue
            if (row.hasChildren && row.id in collapsed) {
                hiddenBelow = row.depth
                add(row.copy(expanded = false))
            } else {
                hiddenBelow = Int.MAX_VALUE
                add(row)
            }
        }
    }
}

/** An item of a scene tree being dragged: which hierarchy it came from, so another cannot take it. */
private data class SceneDrag(val scene: String, val item: String)

/**
 * The scene window: the hierarchy of whatever is open, looked at and worked with the way the project
 * tree is. A right click opens the menu of the item under the pointer, rows drag onto each other, and
 * the selection answers the usual keys.
 */
@Composable
internal fun SceneDock(onFilterOpened: (String) -> Unit) {
    val context = LocalHollowIdeContext.current
    val target = IdeScenes.current ?: WorldObjectScene.target(context)
    SceneTreePanel(target, onFilterOpened)
}

@Composable
internal fun SceneTreePanel(target: SceneTarget?, onFilterOpened: (String) -> Unit = {}, surface: String = "scene-dock") {
    var menu by remember { mutableStateOf<SceneMenu?>(null) }
    var lastClickId by remember(target?.id) { mutableStateOf("") }
    var lastClickAt by remember(target?.id) { mutableStateOf(0L) }

    Column(tags = listOf("ide-panel", "scene-panel"), modifier = Modifier.size(100.percent, 100.percent)) {
        if (target == null) {
            SceneEmptyState(Lang.Hollowengine.Gui.Ide.Windows.SCENE_EMPTY.lang, addHint = false)
            return@Column
        }

        val openMenu = { item: String?, event: UiEvent ->
            val items = target.menu?.invoke(item).orEmpty()
            menu = if (items.isEmpty()) null else SceneMenu(event.x, event.y, items)
        }
        val move = target.onMove
        val search = target.search
        val filter = SceneFilters.of(target.id)
        val query = filter.query.trim()
        val matches = if (query.isNotEmpty()) search?.invoke(query) else null
        val collapsed = remember(target.id, query) { mutableStateMapOf<String, Unit>() }
        val items = matches?.collapseSearchBranches(collapsed.keys) ?: target.items
        fun toggle(id: String) {
            if (matches == null) target.onToggle(id)
            else if (collapsed.remove(id) == null) collapsed[id] = Unit
        }
        val empty = target.items.isEmpty()

        Box(modifier = Modifier.size(100.percent, 0.px).grow(1f)) {
            UiTreeView(
                items = items,
                rowIdPrefix = "$surface-row",
                filterState = filter.takeIf { search != null },
                filterPlaceholder = Lang.Hollowengine.Message.FILTER.lang,
                onFilterOpened = onFilterOpened,
                onToggle = { item -> toggle(item.id) },
                onSelect = { item, event ->
                    if (event.button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                        if (!item.selected) target.onSelect(item.id)
                        openMenu(item.id, event)
                        return@UiTreeView
                    }
                    menu = null
                    val ctrl = event.isCtrlDown()
                    target.onSelect(item.id.takeUnless { item.selected && ctrl })
                    if (event.button == GLFW.GLFW_MOUSE_BUTTON_LEFT && !ctrl && item.hasChildren) {
                        val now = System.currentTimeMillis()
                        if (lastClickId == item.id && now - lastClickAt <= SceneDoubleClickMillis) {
                            lastClickId = ""
                            lastClickAt = 0L
                            toggle(item.id)
                        } else {
                            lastClickId = item.id
                            lastClickAt = now
                        }
                    }
                },
                onBackgroundClick = {
                    menu = null
                    target.onSelect(null)
                },
                onBackgroundContextMenu = { event -> openMenu(null, event) },
                onIconClick = target.onIconClick?.let { click -> { item -> click(item.id) } },
                rowTail = target.rowTail,
                fillRowWidth = false,
                dragItem = if (move == null) null else { item ->
                    UiDragItem(payload = SceneDrag(target.id, item.id), icon = item.icon, label = item.label)
                },
                onDrop = if (move == null && target.onAssetDrop == null) null else { item, dragged ->
                    when (val payload = dragged.payload) {
                        is SceneDrag -> move?.invoke(payload.item, item.id) == true
                        is HollowIdeFileDrag -> target.onAssetDrop?.invoke(item.id, payload) == true
                        else -> false
                    }
                },
                canDrop = { item, dragged ->
                    when (val payload = dragged.payload) {
                        is SceneDrag -> move != null && payload.scene == target.id &&
                                payload.item != item.id && target.canMove(payload.item, item.id)
                        is HollowIdeFileDrag -> target.onAssetDrop != null && target.canDropAsset(item.id, payload)
                        else -> false
                    }
                },
                modifier = Modifier.size(100.percent, 100.percent).onKeyInput { input ->
                    if (input.key == GLFW.GLFW_KEY_ESCAPE && target.items.any { it.selected }) {
                        target.onSelect(null)
                        input.consume()
                        return@onKeyInput
                    }
                    if (target.onKey?.invoke(input) == true) input.consume()
                },
            )
            if (empty) SceneEmptyState(target.hint.orEmpty(), addHint = target.menu != null)
        }

        if (!empty) target.hint?.let { Text(it, tags = listOf("scene-hint")) }

        menu?.let { open ->
            val searchableMenu = open.items.size >= 5 || open.items.any { !it.children.isNullOrEmpty() }
            ContextMenu(
                id = "$surface-context-menu",
                anchorBounds = UiRect(open.x, open.y, 0f, 0f),
                alignment = UiPopupAlignment.Cursor,
                items = open.items,
                search = if (searchableMenu) Lang.Hollowengine.Gui.Ide.Objects.SEARCH_ACTIONS.lang else null,
                onExpandedChange = { if (!it) menu = null },
            )
        }
    }
}

private const val SceneDoubleClickMillis = 350L

private class SceneMenu(val x: Float, val y: Float, val items: List<UiDropdownItem>)

/** What the scene window says when there is nothing in it, framed like the inspector says it. */
@Composable
private fun SceneEmptyState(message: String, addHint: Boolean) {
    Column(tags = listOf("scene-empty"), modifier = Modifier.inputTransparent()) {
        Column(tags = listOf("scene-empty-state")) {
            Image(SceneEmptyIcon, tags = listOf("scene-empty-icon"))
            if (message.isNotEmpty()) Text(message, tags = listOf("scene-empty-text"))
            if (addHint) Text(Lang.Hollowengine.Gui.Ide.Windows.SCENE_ADD_HINT.lang, tags = listOf("scene-empty-hint"))
        }
    }
}

private const val SceneEmptyIcon = Assets.Hollowengine.Textures.Gui.Icons.LAYERS_ID
private const val SceneSearchIcon = Assets.Hollowengine.Textures.Gui.Icons.SEARCH_ID
