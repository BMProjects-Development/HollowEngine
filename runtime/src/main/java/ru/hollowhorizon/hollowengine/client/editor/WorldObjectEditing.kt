package ru.hollowhorizon.hollowengine.client.editor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import net.minecraft.client.Minecraft
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.ui.entity.EntityEditorClient
import ru.hollowhorizon.hollowengine.client.ui.ide.WorldObjectParts
import ru.hollowhorizon.hollowengine.client.ui.ide.WorldObjectScene
import ru.hollowhorizon.hollowengine.client.ui.ide.WorldSceneComponentEditor
import ru.hollowhorizon.hollowengine.client.ui.ide.WorldSceneSelection
import ru.hollowhorizon.hollowengine.client.ui.notification.HollowNotifications
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.sync.EntityStateSync
import ru.hollowhorizon.hollowengine.common.colliders.resolveNodeWorldTransform
import ru.hollowhorizon.hollowengine.common.entities.objects.*
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import java.util.*
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

/** What editor does to world objects: placing, selecting, moving, regrouping and removing them. */
@ClientOnly
object WorldObjectEditing {
    /** How far away the gizmo still boxes objects; beyond that they are picked from the scene window. */
    const val GIZMO_REACH = 64.0

    /** How far in front of the player an object is placed when nothing says where. */
    private const val PLACE_DISTANCE = 3.0

    /** The ground probe starts this far above the origin, so an object already standing finds its own floor. */
    private const val GROUND_PROBE_LIFT = 0.05

    /** How far down the ground probe looks, in blocks. */
    private const val GROUND_PROBE_DEPTH = 256.0

    const val LANG = "hollowengine.gui.ide.objects"

    const val WORLD_ICON = Assets.Hollowengine.Textures.Gui.Icons.WORLD_ID
    const val EMPTY_ICON = Assets.Hollowengine.Textures.Gui.Icons.BOX_ID
    const val FAVORITE_ICON = Assets.Hollowengine.Textures.Gui.Icons.STAR_ID
    private const val COPY_ICON = Assets.Hollowengine.Textures.Gui.Icons.COPY_ID
    private const val RESET_ICON = Assets.Hollowengine.Textures.Gui.Icons.RELOAD_ID
    private const val DROP_ICON = Assets.Hollowengine.Textures.Gui.Icons.ARROW_ID
    private const val GO_TO_ICON = Assets.Hollowengine.Textures.Gui.Icons.EYE_ID
    private const val LINK_ICON = Assets.Hollowengine.Textures.Gui.Icons.LINK_ID
    private const val DELETE_ICON = Assets.Hollowengine.Textures.Gui.Icons.REMOVE_ID

    private data class PendingBranchSelection(
        val entityUuid: UUID,
        val branchAddress: SceneAddress?,
        val selectEntity: Boolean,
    )

    private var pendingSelection: PendingBranchSelection? = null

    @Volatile
    private var selectionHookInstalled = false

    fun spawn(
        prefab: ScenePrefab,
        position: Vec3,
        name: String? = null,
    ) {
        SpawnPrefabPacket(prefab, position, name).send()
    }

    /** An empty world object placed in front of the player. */
    fun spawnEmpty() {
        val player = Minecraft.getInstance().player ?: return
        val at = player.eyePosition.add(player.lookAngle.scale(PLACE_DISTANCE))
        spawn(ScenePrefab.empty(), at)
    }

    fun delete(objects: Collection<WorldObjectEntity>) {
        if (objects.isEmpty()) return
        if (objects.any { WorldInspector.holds(it.id) }) WorldInspector.close()
        RemoveWorldObjectsPacket(objects.map { it.id }).send()
    }

    /** Puts the object into the inspector and under the gizmo. */
    fun select(entityId: Int) {
        WorldInspector.select(entityId)
        TransformGizmoEditor.select(entityId)
    }

    /** The selected object, when the inspector holds one that is loaded. */
    fun selected(): WorldObjectEntity? {
        val id = WorldInspector.selectedEntityId ?: return null
        return Minecraft.getInstance().level?.getEntity(id) as? WorldObjectEntity
    }

    /** The bookmarked objects of the world, as the server last sent them. */
    var favorites by mutableStateOf<List<WorldObjectFavorite>>(emptyList())
        private set

    fun acceptFavorites(list: List<WorldObjectFavorite>) {
        favorites = list
    }

    fun isFavorite(uuid: UUID): Boolean = favorites.any { it.uuid == uuid }

    fun setFavorite(uuid: UUID, favorite: Boolean) {
        SetWorldObjectFavoritePacket(uuid, favorite).send()
    }

    fun requestFavorites() {
        RequestWorldObjectFavoritesPacket().send()
    }

    fun duplicate(target: WorldObjectEntity) {
        DuplicateWorldObjectPacket(target.id).send()
    }

    /** Takes the player to the object, wherever it is; one that is only bookmarked loads when they get there. */
    fun goTo(uuid: UUID) {
        GoToWorldObjectPacket(uuid).send()
    }

    fun copyId(uuid: UUID) {
        Minecraft.getInstance().keyboardHandler.clipboard = uuid.toString()
        HollowNotifications.info(Lang.Hollowengine.Gui.Ide.Objects.ID_COPIED.lang)
    }

    internal fun sceneEditRejected() {
        HollowNotifications.info(Lang.Hollowengine.Gui.Ide.Objects.EDIT_CONFLICT.lang)
    }

    internal fun onBranchOpResult(result: WorldBranchOpResultPacket) {
        ensureSelectionHook()
        if (result.recordHistory) WorldObjectHistory.recordBranchOp(result)
        WorldObjectParts.clear()
        WorldObjectScene.expand(result.targetEntityUuid.toString())
        val selectEntity = result.kind == WorldBranchOpKind.EXTRACT && result.selectExtractedEntity
        pendingSelection = PendingBranchSelection(
            entityUuid = result.targetEntityUuid,
            branchAddress = result.selectedBranch,
            selectEntity = selectEntity,
        )
        flushPendingSelection()
    }

    private fun ensureSelectionHook() {
        if (selectionHookInstalled) return
        synchronized(this) {
            if (selectionHookInstalled) return
            selectionHookInstalled = true
            WorldObjects.onChanged { level ->
                if (level.isClientSide) flushPendingSelection()
            }
            EntityStateSync.onReceived { entity ->
                if (entity.level().isClientSide && entity is WorldObjectEntity) flushPendingSelection()
            }
        }
    }

    private fun flushPendingSelection() {
        val pending = pendingSelection ?: return
        val level = Minecraft.getInstance().level ?: return
        val entity = WorldObjects.find(level, pending.entityUuid) ?: return
        if (pending.selectEntity) {
            pendingSelection = null
            select(entity.id)
            return
        }
        val branchAddress = pending.branchAddress ?: run {
            pendingSelection = null
            return
        }
        val root = entity.sceneObjectOrNull ?: return
        if (root.scene.resolve(branchAddress) == null) return
        pendingSelection = null
        WorldObjectScene.expand(entity.uuid.toString())
        WorldObjectParts.select(WorldSceneSelection(entity.id, entity.uuid, branchAddress))
    }

    /** Lowers the object straight down until its origin rests on the first solid thing below it. */
    fun dropToGround(target: WorldObjectEntity) {
        if (target.constrainedPlacement) return
        val minecraft = Minecraft.getInstance()
        val level = minecraft.level ?: return
        val player = minecraft.player ?: return
        val current = WorldObjectTransform.capture(target)
        val origin = current.worldPosition
        val from = Vec3(origin.x, origin.y + GROUND_PROBE_LIFT, origin.z)
        val hit = level.clip(
            ClipContext(
                from,
                from.subtract(0.0, GROUND_PROBE_DEPTH, 0.0),
                ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE,
                player
            )
        )
        if (hit.type == HitResult.Type.MISS) return
        origin.y = hit.location.y
        if (place(target, current.withWorldPose(origin))) WorldObjectHistory.recordPose(target, current)
    }

    /**
     * What can be done to [target]: same in scene window and in the world. [inScene] adds what only
     * makes sense from a list, like going to an object that is not in view.
     */
    fun menu(target: WorldObjectEntity, inScene: Boolean): List<UiDropdownItem> = buildList {
        addAll(WorldSceneComponentEditor.addMenu(target))
        add(
            UiDropdownItem(
                Lang.Hollowengine.Gui.Ide.Objects.DUPLICATE.lang,
                mark = UiMenuParts.icon(COPY_ICON),
                tail = UiMenuParts.shortcut(HollowKeys.DUPLICATE.shortcut)
            ) { duplicate(target) })

        add(
            UiDropdownItem(
                Lang.Hollowengine.Gui.Ide.Objects.RESET_TRANSFORM.lang, mark = UiMenuParts.icon(RESET_ICON), separatorBefore = true
            ) { resetRotationAndScale(target) })
        add(UiDropdownItem(Lang.Hollowengine.Gui.Ide.Objects.DROP_TO_GROUND.lang, mark = UiMenuParts.icon(DROP_ICON)) { dropToGround(target) })
        if (inScene) add(UiDropdownItem(Lang.Hollowengine.Gui.Ide.Objects.GO_TO.lang, mark = UiMenuParts.icon(GO_TO_ICON)) { goTo(target.uuid) })

        val favorite = isFavorite(target.uuid)
        add(
            UiDropdownItem(
                if (favorite) Lang.Hollowengine.Gui.Ide.Objects.FAVORITE_REMOVE.lang else Lang.Hollowengine.Gui.Ide.Objects.FAVORITE_ADD.lang,
                mark = UiMenuParts.icon(FAVORITE_ICON),
                separatorBefore = true,
            ) { setFavorite(target.uuid, !favorite) })
        add(UiDropdownItem(Lang.Hollowengine.Gui.Ide.Objects.COPY_ID.lang, mark = UiMenuParts.icon(LINK_ICON)) { copyId(target.uuid) })
        add(
            UiDropdownItem(
                Lang.Hollowengine.Gui.Ide.Objects.DELETE.lang,
                mark = UiMenuParts.icon(DELETE_ICON),
                separatorBefore = true,
                tail = UiMenuParts.shortcut(HollowKeys.DELETE.shortcut)
            ) { delete(listOf(target)) })
    }

    /** Delete and duplicate on the selected object; true when [key] was one of them. */
    fun handleShortcut(key: Int, modifiers: Int): Boolean {
        val target = selected() ?: return false
        when {
            HollowKeys.DELETE.matches(key, modifiers) -> delete(listOf(target))
            HollowKeys.DUPLICATE.matches(key, modifiers) -> duplicate(target)
            else -> return false
        }
        return true
    }

    /** World pose that gizmo handles. */
    internal fun gizmoTransform(target: WorldObjectEntity, partialTick: Float): TrsTransformF {
        return resolveNodeWorldTransform(target, partialTick, target.sceneObjectOrNull?.localTransform)
    }

    /** World-space bounds for editor selection and outlines. */
    fun bounds(target: WorldObjectEntity, partialTick: Float): AABB {
        target.sceneObjectOrNull?.selectionBounds(target, partialTick)?.let { return it }
        val position = target.positionAt(partialTick)
        return target.boundingBox.move(position.x - target.x, position.y - target.y, position.z - target.z)
    }

    /** Moves the object to where the gizmo left it. */
    internal fun applyGizmo(target: WorldObjectEntity, values: GizmoTransformValues) {
        if (target.constrainedPlacement) return
        val current = WorldObjectTransform.capture(target)
        val origin = current.worldPosition
        // Preserve the double-precision coordinates on axes the float gizmo did not move.
        if (values.translation.x != origin.x.toFloat()) origin.x = values.translation.x.toDouble()
        if (values.translation.y != origin.y.toFloat()) origin.y = values.translation.y.toDouble()
        if (values.translation.z != origin.z.toFloat()) origin.z = values.translation.z.toDouble()
        place(target, current.withWorldPose(origin, values.rotation, values.scale))
    }

    /** Clears the object's own rotation and scale, keeping its position in the world. */
    internal fun resetRotationAndScale(target: WorldObjectEntity) {
        if (target.constrainedPlacement) return
        val before = WorldObjectTransform.capture(target)
        if (place(target, WorldObjectTransform(before.worldPosition, TrsTransformF()))) {
            WorldObjectHistory.recordPose(target, before)
        }
    }

    /** The gizmo let go of the object: one step back in the history, and the inspector, if it shows it, is out of date now. */
    internal fun finishGizmo(target: WorldObjectEntity) {
        WorldObjectHistory.finishGizmo(target)
        refreshInspector(target)
    }

    internal fun refreshInspector(target: WorldObjectEntity) {
        if (WorldInspector.holds(target.id)) EntityEditorClient.request(
            target, EntityEditorClient.Destination.INSPECTOR
        )
    }

    internal fun place(target: WorldObjectEntity, transform: WorldObjectTransform): Boolean {
        if (!transform.applyTo(target)) return false
        WorldInspector.previewPlacement(target, transform)
        val local = transform.localTransform
        val sequence = AttachmentRegistry.attachments(target).nextSceneEditSequence()
        WorldObjectPosePacket(
            entityId = target.id,
            x = transform.position.x,
            y = transform.position.y,
            z = transform.position.z,
            orientation = transform.orientation.let { listOf(it.x, it.y, it.z, it.w) },
            rotation = listOf(local.rotation.x, local.rotation.y, local.rotation.z, local.rotation.w),
            scale = listOf(local.scale.x, local.scale.y, local.scale.z),
            translation = listOf(local.translation.x, local.translation.y, local.translation.z),
            sequence = sequence,
        ).send()
        return true
    }
}
