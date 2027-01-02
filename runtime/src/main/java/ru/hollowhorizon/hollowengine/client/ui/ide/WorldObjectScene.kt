package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.*
import net.minecraft.client.Minecraft
import net.minecraft.world.level.Level
import ru.hollowhorizon.hollowengine.client.editor.WorldInspector
import ru.hollowhorizon.hollowengine.client.editor.WorldObjectEditing
import ru.hollowhorizon.hollowengine.client.editor.WorldToScreenProjector
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.SceneNodeEyeButton
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdown
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiKeyInput
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiTreeItem
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneOrNull
import ru.hollowhorizon.hollowengine.common.entities.objects.LookupWorldObjectPacket
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectFavorite
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjects
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.tick.TickEvent
import ru.hollowhorizon.hollowengine.common.scene.sceneModels
import ru.hollowhorizon.hollowengine.common.utils.PlayerPermissions
import java.util.*
import ru.hollowhorizon.hollowengine.generated.Assets

/** One loaded object as scene window lists it, read off entity on game thread. */
private data class WorldObjectRow(
    val entityId: Int,
    val uuid: UUID,
    val label: String,
    val icon: String,
    val hasParts: Boolean,
    /** Whether the object itself falls within the chosen [WorldSceneScope]. */
    val inScope: Boolean,
    val sceneRevision: Int,
)

/** How much of the level, that scene window lists. Search always looks through every loaded object. */
internal enum class WorldSceneScope(val key: String) {
    NEARBY("scope.nearby"), IN_VIEW("scope.in_view"), LOADED("scope.loaded"),
}

internal sealed interface WorldObjectUuidLookupState {
    data object Pending : WorldObjectUuidLookupState
    data class Found(val name: String, val dimension: String) : WorldObjectUuidLookupState
    data object NotFound : WorldObjectUuidLookupState
}

/**
 * Pure generation-tracked cache for pasted-UUID lookups in the world scene search box:
 * invalidates on query change/clear, ignores stale/late replies, and supports explicit retry on misses.
 */
internal class WorldObjectUuidLookupCache(
    private val onStateChanged: () -> Unit = {},
) {
    var activeUuid: UUID? = null
        private set
    var requestId: Int = 0
        private set
    var state: WorldObjectUuidLookupState? = null
        private set

    fun query(directUuid: UUID?, sendRequest: (UUID, Int) -> Unit): WorldObjectUuidLookupState? {
        if (directUuid == null) {
            invalidate()
            return null
        }
        if (activeUuid == directUuid && state != null) {
            return state
        }
        val nextId = ++requestId
        activeUuid = directUuid
        state = WorldObjectUuidLookupState.Pending
        sendRequest(directUuid, nextId)
        return state
    }

    fun accept(uuid: UUID, replyRequestId: Int, found: Boolean, name: String, dimension: String): Boolean {
        if (uuid != activeUuid || replyRequestId != requestId) return false
        state = if (found) WorldObjectUuidLookupState.Found(name, dimension) else WorldObjectUuidLookupState.NotFound
        onStateChanged()
        return true
    }

    fun retry(uuid: UUID, sendRequest: (UUID, Int) -> Unit): Boolean {
        if (activeUuid != uuid || state !is WorldObjectUuidLookupState.NotFound) return false
        val nextId = ++requestId
        state = WorldObjectUuidLookupState.Pending
        onStateChanged()
        sendRequest(uuid, nextId)
        return true
    }

    fun clear() {
        if (invalidate()) onStateChanged()
    }

    private fun invalidate(): Boolean {
        if (activeUuid == null && state == null) return false
        activeUuid = null
        state = null
        requestId++
        return true
    }
}

/**
 * Objects of the level the player is in, as the scene window shows them while no open file has a
 * hierarchy of its own.
 */
@ClientOnly
internal object WorldObjectScene {
    const val SCENE_ID = "world-objects"
    private const val ROOT = "world"
    private const val FAVORITES = "favorites"
    private const val FAVORITE_ROW = "fav:"
    private const val UNLOADED_ROW = "unloaded:"
    private const val LOOKUP_PENDING_ROW = "lookup-pending:"
    private const val LOOKUP_MISSING_ROW = "lookup-missing:"
    private const val LANG = WorldObjectEditing.LANG

    /** In blocks from the camera: what "nearby" means, and how far "in view" still looks. */
    private const val NEARBY_DISTANCE = 64.0
    private const val VIEW_DISTANCE = 128.0

    /** Ticks between looks at what the camera can see, while the scope depends on it. */
    private const val SCOPE_REFRESH_TICKS = 10

    private const val MODEL_ICON = Assets.Hollowengine.Textures.Gui.Icons.Files.MODEL_ID

    /** Rebuilt on the game thread after a change, read by the scene window's composition. */
    private var rows by mutableStateOf<List<WorldObjectRow>>(emptyList())
    /** The world and favorites rows start open and are closed by hand; every other row starts closed. */
    private val collapsed = mutableStateListOf<String>()
    private val expanded = mutableStateListOf<String>()
    private var dirty = true
    private var ticksToScope = 0

    private var scope by mutableStateOf(WorldSceneScope.NEARBY)
    private var scopeMenuOpen by mutableStateOf(false)

    /** The level favorites were last asked for, while the player may edit it. */
    private var favoritesAskedFor: Level? = null

    private var uuidLookupRevision by mutableStateOf(0)
    private val uuidLookup = WorldObjectUuidLookupCache { uuidLookupRevision++ }

    internal fun acceptLookup(uuid: UUID, requestId: Int, found: Boolean, name: String, dimension: String) {
        uuidLookup.accept(uuid, requestId, found, name, dimension)
    }

    init {
        WorldObjects.onChanged { level -> if (level.isClientSide) dirty = true }
    }

    @SubscribeEvent
    fun onClientTick(event: TickEvent.Client) {
        val level = event.minecraft.level
        val permitted = event.minecraft.player?.hasPermissions(PlayerPermissions.GAMEMASTER) == true
        val asking = level?.takeIf { permitted }
        if (asking !== favoritesAskedFor) {
            favoritesAskedFor = asking
            uuidLookup.clear()
            if (asking != null) WorldObjectEditing.requestFavorites() else WorldObjectEditing.acceptFavorites(emptyList())
        }

        val cameraMoved = scope != WorldSceneScope.LOADED && --ticksToScope <= 0
        if (!dirty && !cameraMoved) return
        dirty = false
        ticksToScope = SCOPE_REFRESH_TICKS
        val updated = level?.let(WorldObjects::all).orEmpty().map(::rowOf)
            .sortedWith(compareBy({ it.label.lowercase() }, { it.entityId }))
        if (updated != rows) rows = updated

    }

    private fun rowOf(entity: WorldObjectEntity): WorldObjectRow {
        val root = entity.sceneObjectOrNull
        val models = entity.sceneModels()
        val model = models.firstOrNull { !it.isEmpty } ?: models.firstOrNull()
        val components = root?.components.orEmpty()
        val icon = if (model?.isEmpty == false) MODEL_ICON else
            components.values.firstOrNull()?.let(::componentIcon)
                ?: WorldObjectEditing.EMPTY_ICON
        if (entity.uuid.toString() in expanded && root != null && WorldObjectParts.isModelLoading(root)) dirty = true
        val hasParts = model != null || (root != null && WorldObjectParts.hasVisibleParts(root)) ||
            entity.sceneOrNull?.let { scene ->
                scene.children.any { it !== root } || WorldObjectParts.visibleComponents(scene).isNotEmpty()
            } == true
        return WorldObjectRow(
            entity.id, entity.uuid, entity.name.string, icon, hasParts,
            inScope(entity), AttachmentRegistry.attachmentsOrNull(entity)?.sceneRevision ?: 0,
        )
    }

    private fun inScope(entity: WorldObjectEntity): Boolean {
        val camera = WorldToScreenProjector.cameraPosition
        val position = entity.positionAt(1f)
        val distance = camera.distanceToSqr(position.x, position.y, position.z)
        return when (scope) {
            WorldSceneScope.LOADED -> true
            WorldSceneScope.NEARBY -> distance <= NEARBY_DISTANCE * NEARBY_DISTANCE
            WorldSceneScope.IN_VIEW -> {
                if (distance > VIEW_DISTANCE * VIEW_DISTANCE) return false
                val screen = WorldToScreenProjector.project(position.x, position.y + entity.bbHeight * 0.5, position.z)
                screen.onScreen && screen.x in 0f..WorldToScreenProjector.width && screen.y in 0f..WorldToScreenProjector.height
            }
        }
    }

    /** Whether the player may edit the world, which is when the scene window lists its objects. */
    fun isAvailable(): Boolean = Minecraft.getInstance().player?.hasPermissions(PlayerPermissions.GAMEMASTER) == true

    /** The choice of what part of the level to list, for the window's header. */
    val toolbar: @Composable () -> Unit = { ScopeToolbar() }

    /** The hierarchy for the scene window, or null for a player who may not edit the world. */
    fun target(context: HollowIdeContext? = null): SceneTarget? {
        if (!isAvailable()) return null
        val all = rows
        val favorites = WorldObjectEditing.favorites
        val selected = WorldInspector.selectedEntityId
        val byId = all.associateBy { it.uuid }

        return SceneTarget(
            id = SCENE_ID,
            items = tree(all.filter { it.inScope }, favorites, byId, selected, expandAll = false),
            onSelect = ::select,
            onToggle = ::toggle,
            hint = "$LANG.empty".lang.takeIf { all.isEmpty() },
            menu = { id -> menu(id, byId, context) },
            onKey = ::handleKey,
            onMove = ::move,
            canMove = { dragged, target -> canMove(dragged, target, byId) },
            canDropAsset = { target, file ->
                val owner = objectOf(target)?.sceneObjectOrNull ?: selectionOf(target)?.takeIf { it.isNode }?.let { row ->
                    WorldSceneComponentEditor.entity(row)?.let { WorldSceneComponentEditor.owner(it, row.address) }
                }
                owner != null && SceneAssetDrop.accepts(file, owner)
            },
            onAssetDrop = { target, file ->
                val selection = selectionOf(target)
                val entity = objectOf(target) ?: selection?.let { objectOf(it.uuid.toString()) }
                entity != null && WorldSceneComponentEditor.placeAsset(file, entity, selection?.address)
            },
            search = { query ->
                val matches = all.filter {
                    it.label.contains(query, ignoreCase = true) ||
                        it.uuid.toString().contains(query, ignoreCase = true)
                }
                val favoriteMatches = favorites.filter {
                    it.name.contains(query, ignoreCase = true) ||
                        it.uuid.toString().contains(query, ignoreCase = true)
                }
                val items = tree(matches, favoriteMatches, byId, selected, expandAll = true).toMutableList()
                uuidLookupRevision
                val directUuid = parseUuid(query.trim())
                    ?.takeIf { it !in byId && favorites.none { favorite -> favorite.uuid == it } }
                val state = uuidLookup.query(directUuid) { id, reqId ->
                    LookupWorldObjectPacket(id, reqId).send()
                }
                if (directUuid != null && state != null) {
                    items += when (state) {
                        WorldObjectUuidLookupState.Pending -> UiTreeItem(
                            id = LOOKUP_PENDING_ROW + directUuid,
                            label = "$LANG.lookup_searching".lang(directUuid.toString()),
                            depth = 1,
                            payload = null,
                            icon = WorldObjectEditing.WORLD_ICON,
                        )

                        is WorldObjectUuidLookupState.Found -> UiTreeItem(
                            id = UNLOADED_ROW + directUuid,
                            label = "$LANG.not_loaded".lang(state.name.ifBlank { directUuid.toString() }),
                            depth = 1,
                            payload = null,
                            icon = WorldObjectEditing.WORLD_ICON,
                        )

                        WorldObjectUuidLookupState.NotFound -> UiTreeItem(
                            id = LOOKUP_MISSING_ROW + directUuid,
                            label = "$LANG.lookup_not_found".lang(directUuid.toString()),
                            depth = 1,
                            payload = null,
                            icon = WorldObjectEditing.EMPTY_ICON,
                        )
                    }
                }
                items
            },
            toolbar = toolbar,
            rowTail = { item ->
                val selection = selectionOf(item.id)?.takeIf { it.isNode } ?: return@SceneTarget
                val enabled = WorldSceneComponentEditor.isNodeEnabled(selection) ?: return@SceneTarget
                SceneNodeEyeButton("world-scene-eye-${item.id}", enabled) {
                    WorldSceneComponentEditor.toggleNodeEnabled(selection)
                }
            },
        )
    }

    private fun tree(
        shown: List<WorldObjectRow>,
        favorites: List<WorldObjectFavorite>,
        byId: Map<UUID, WorldObjectRow>,
        selected: Int?,
        expandAll: Boolean,
    ): List<UiTreeItem<Any?>> {
        val items = ArrayList<UiTreeItem<Any?>>()
        fun open(id: String) = expandAll || if (id == ROOT || id == FAVORITES) id !in collapsed else id in expanded

        if (favorites.isNotEmpty()) {
            items += UiTreeItem(
                id = FAVORITES,
                label = "$LANG.favorites".lang,
                depth = 0,
                payload = null,
                icon = WorldObjectEditing.FAVORITE_ICON,
                hasChildren = true,
                expanded = open(FAVORITES),
            )
            if (open(FAVORITES)) favorites.forEach { favorite ->
                val loaded = byId[favorite.uuid]
                items += UiTreeItem(
                    id = FAVORITE_ROW + favorite.uuid,
                    label = loaded?.label ?: "$LANG.not_loaded".lang(favorite.name),
                    depth = 1,
                    payload = loaded?.entityId,
                    icon = loaded?.icon ?: WorldObjectEditing.FAVORITE_ICON,
                    selected = loaded != null && loaded.entityId == selected,
                )
            }
        }

        items += UiTreeItem(
            id = ROOT,
            label = "$LANG.world".lang,
            depth = 0,
            payload = null,
            icon = WorldObjectEditing.WORLD_ICON,
            hasChildren = shown.isNotEmpty(),
            expanded = open(ROOT),
        )

        if (open(ROOT)) {
            shown.forEach { row ->
                val id = row.uuid.toString()
                items += UiTreeItem(
                    id = id,
                    label = row.label,
                    depth = 1,
                    payload = row.entityId,
                    icon = row.icon,
                    hasChildren = row.hasParts,
                    expanded = open(id),
                    selected = row.entityId == selected && WorldObjectParts.selected == null,
                )
                if (!open(id)) return@forEach
                val entity = objectOf(id) ?: return@forEach
                val scene = entity.sceneOrNull ?: return@forEach
                val model = entity.sceneObjectOrNull
                val owner = if (model != null && scene.children.size == 1) model else scene
                WorldObjectParts.appendRows(items, row.uuid, row.entityId, owner, 2, ::open)
            }
        }
        return items
    }

    @Composable
    private fun ScopeToolbar() {
        val current = scope
        UiDropdown(
            id = "world-scene-scope",
            label = "$LANG.${current.key}".lang,
            expanded = scopeMenuOpen,
            onExpandedChange = { scopeMenuOpen = it },
            tags = listOf("panel-dropdown"),
            items = WorldSceneScope.entries.map { option ->
                UiDropdownItem("$LANG.${option.key}".lang, mark = UiMenuParts.radio(option == current)) {
                    scope = option
                    dirty = true
                    scopeMenuOpen = false
                }
            },
        )
    }

    /** Opens or closes [id]; an object's parts are read only while it is open, so opening one looks them up. */
    private fun toggle(id: String) {
        val list = if (id == ROOT || id == FAVORITES) collapsed else expanded
        if (!list.remove(id)) list += id
        dirty = true
    }

    private fun select(id: String?) {
        selectionOf(id)?.let { selection ->
            WorldObjectParts.select(selection)
            return
        }
        WorldObjectParts.clear()
        val target = id?.let(::objectOf)
        if (target == null) {
            WorldInspector.close()
            return
        }
        if (WorldInspector.holds(target.id)) WorldInspector.reveal()
        WorldObjectEditing.select(target.id)
    }

    /** Opens the row [id], so what was just put under it shows. */
    fun expand(id: String) {
        if (id in expanded) return
        expanded += id
        dirty = true
    }

    fun revisionOf(uuid: UUID): Int = rows.firstOrNull { it.uuid == uuid }?.sceneRevision ?: 0

    /** The scene node or component a tree row stands for. */
    private fun selectionOf(id: String?): WorldSceneSelection? {
        val (uuid, address, componentId) = id?.let(WorldObjectParts::parse) ?: return null
        val entityId = rows.firstOrNull { it.uuid == uuid }?.entityId ?: objectOf(uuid.toString())?.id ?: return null
        return WorldSceneSelection(entityId, uuid, address, componentId)
    }

    private fun menu(id: String?, byId: Map<UUID, WorldObjectRow>, context: HollowIdeContext?): List<UiDropdownItem> {
        selectionOf(id)?.let { return WorldObjectParts.menu(it) }
        if (id == null || id == ROOT) {
            return listOf(
                UiDropdownItem(
                    "$LANG.create_empty".lang,
                    mark = UiMenuParts.icon(WorldObjectEditing.EMPTY_ICON)
                ) { WorldObjectEditing.spawnEmpty() },
            ) + context?.let { ide -> HollowIdeExtensionPoints.WORLD_SCENE_ACTIONS.extensions.map { it.item(ide) } }.orEmpty()
        }
        objectOf(id)?.let { return WorldObjectEditing.menu(it, inScene = true) }
        val unloadedUuid = unloadedUuid(id)?.takeIf { it !in byId }
        if (unloadedUuid != null) {
            return listOf(
                UiDropdownItem("$LANG.go_to".lang, mark = UiMenuParts.icon(WorldObjectEditing.WORLD_ICON)) {
                    WorldObjectEditing.goTo(unloadedUuid)
                },
                UiDropdownItem("$LANG.favorite_add".lang, mark = UiMenuParts.icon(WorldObjectEditing.FAVORITE_ICON)) {
                    WorldObjectEditing.setFavorite(unloadedUuid, true)
                },
            )
        }
        val missingUuid = missingLookupUuid(id)?.takeIf { it !in byId }
        if (missingUuid != null) {
            return listOf(
                UiDropdownItem("$LANG.lookup_retry".lang, mark = UiMenuParts.icon(WorldObjectEditing.WORLD_ICON)) {
                    uuidLookup.retry(missingUuid) { uuid, reqId -> LookupWorldObjectPacket(uuid, reqId).send() }
                },
            )
        }
        val bookmarked = favoriteUuid(id)?.takeIf { it !in byId } ?: return emptyList()
        return listOf(
            UiDropdownItem("$LANG.go_to".lang, mark = UiMenuParts.icon(WorldObjectEditing.WORLD_ICON)) {
                WorldObjectEditing.goTo(
                    bookmarked
                )
            },
            UiDropdownItem("$LANG.favorite_remove".lang, mark = UiMenuParts.icon(WorldObjectEditing.FAVORITE_ICON)) {
                WorldObjectEditing.setFavorite(bookmarked, false)
            },
        )
    }

    private fun handleKey(input: UiKeyInput): Boolean {
        if (input.repeat) return false
        if (WorldObjectParts.handleKey(input.key, input.modifiers)) return true
        return WorldObjectEditing.handleShortcut(input.key, input.modifiers)
    }

    private fun move(dragged: String, target: String): Boolean {
        selectionOf(dragged)?.let { source ->
            if (target == ROOT) return WorldSceneComponentEditor.extractBranch(source)
            val targetSelection = selectionOf(target)
            if (targetSelection != null) {
                return if (targetSelection.uuid == source.uuid) WorldSceneComponentEditor.move(source, targetSelection)
                else objectOf(targetSelection.uuid.toString())?.let {
                    WorldSceneComponentEditor.transferBranch(source, it, targetSelection)
                } == true
            }
            val targetEntity = objectOf(target) ?: return false
            return if (targetEntity.uuid == source.uuid) WorldSceneComponentEditor.move(source, null)
            else WorldSceneComponentEditor.transferBranch(source, targetEntity, null)
        }
        val moved = objectOf(dragged) ?: return false
        if (target == FAVORITES) {
            WorldObjectEditing.setFavorite(moved.uuid, true)
            return true
        }
        return false
    }

    /** Whether [dragged] can move to [target] (reparent within scene, transfer to another object, extract to world, or favorite). */
    private fun canMove(dragged: String, target: String, byId: Map<UUID, WorldObjectRow>): Boolean {
        selectionOf(dragged)?.let { source ->
            if (target == ROOT) return WorldSceneComponentEditor.canExtractBranch(source)
            val targetSelection = selectionOf(target)
            if (targetSelection != null) {
                return if (targetSelection.uuid == source.uuid) WorldSceneComponentEditor.canMove(source, targetSelection)
                else objectOf(targetSelection.uuid.toString())?.let {
                    WorldSceneComponentEditor.canTransferBranch(source, it, targetSelection)
                } == true
            }
            val targetEntity = objectOf(target) ?: return false
            return if (targetEntity.uuid == source.uuid) WorldSceneComponentEditor.canMove(source, null)
            else WorldSceneComponentEditor.canTransferBranch(source, targetEntity, null)
        }
        parseUuid(dragged)?.takeIf(byId::containsKey) ?: return false
        return target == FAVORITES
    }

    /** The loaded object a row stands for, whether it is listed in the hierarchy or among the bookmarks. */
    private fun objectOf(id: String): WorldObjectEntity? {
        val uuid = parseUuid(id) ?: favoriteUuid(id) ?: return null
        val level = Minecraft.getInstance().level ?: return null
        return WorldObjects.find(level, uuid)
    }

    private fun favoriteUuid(id: String): UUID? =
        id.takeIf { it.startsWith(FAVORITE_ROW) }?.removePrefix(FAVORITE_ROW)?.let(::parseUuid)

    private fun unloadedUuid(id: String): UUID? =
        id.takeIf { it.startsWith(UNLOADED_ROW) }?.removePrefix(UNLOADED_ROW)?.let(::parseUuid)

    private fun missingLookupUuid(id: String): UUID? =
        id.takeIf { it.startsWith(LOOKUP_MISSING_ROW) }?.removePrefix(LOOKUP_MISSING_ROW)?.let(::parseUuid)

    private fun parseUuid(id: String): UUID? = runCatching { UUID.fromString(id) }.getOrNull()
}
