package ru.hollowhorizon.hollowengine.client.editor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import net.minecraft.client.Minecraft
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.client.utils.math.rotateBy
import ru.hollowhorizon.hollowengine.client.utils.math.conjugate
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.render.buildNodeRenderBounds
import ru.hollowhorizon.hollowengine.client.scene.ensureModelsReady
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
import ru.hollowhorizon.hollowengine.common.scene.SceneConstraintSolver
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.scene.calculateBounds
import ru.hollowhorizon.hollowengine.common.scene.copyValidatedPoseTo
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.*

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

    const val WORLD_ICON = "hollowengine:textures/gui/icons/world.svg"
    const val EMPTY_ICON = "hollowengine:textures/gui/icons/box.svg"
    const val FAVORITE_ICON = "hollowengine:textures/gui/icons/star.svg"
    private const val COPY_ICON = "hollowengine:textures/gui/icons/copy.svg"
    private const val RESET_ICON = "hollowengine:textures/gui/icons/reload.svg"
    private const val DROP_ICON = "hollowengine:textures/gui/icons/arrow.svg"
    private const val GO_TO_ICON = "hollowengine:textures/gui/icons/eye.svg"
    private const val LINK_ICON = "hollowengine:textures/gui/icons/link.svg"
    private const val DELETE_ICON = "hollowengine:textures/gui/icons/remove.svg"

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
        HollowNotifications.info("$LANG.id_copied".lang)
    }

    internal fun sceneEditRejected() {
        HollowNotifications.info("$LANG.edit_conflict".lang)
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
        val minecraft = Minecraft.getInstance()
        val level = minecraft.level ?: return
        val player = minecraft.player ?: return
        val current = WorldObjectHistory.capture(target)
        val local = current.localTransform
        val offset = local.translation.rotateBy(current.orientation)
        val worldX = current.position.x + offset.x
        val worldY = current.position.y + offset.y
        val worldZ = current.position.z + offset.z
        val from = Vec3(worldX, worldY + GROUND_PROBE_LIFT, worldZ)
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
        val next = WorldObjectTransform(
            position = Vector3d(worldX, hit.location.y, worldZ),
            orientation = current.orientation,
            localTransform = TrsTransformF().setCompositionOf(Vec3f.ZERO, local.rotation, local.scale),
        )
        place(target, next)
        WorldObjectHistory.recordPose(target, current)
    }

    /**
     * What can be done to [target]: same in scene window and in the world. [inScene] adds what only
     * makes sense from a list, like going to an object that is not in view.
     */
    fun menu(target: WorldObjectEntity, inScene: Boolean): List<UiDropdownItem> = buildList {
        addAll(WorldSceneComponentEditor.addMenu(target))
        add(
            UiDropdownItem(
                "$LANG.duplicate".lang,
                mark = UiMenuParts.icon(COPY_ICON),
                tail = UiMenuParts.shortcut(HollowKeys.DUPLICATE.shortcut)
            ) { duplicate(target) })

        add(
            UiDropdownItem(
                "$LANG.reset_transform".lang, mark = UiMenuParts.icon(RESET_ICON), separatorBefore = true
            ) { resetRotationAndScale(target) })
        add(UiDropdownItem("$LANG.drop_to_ground".lang, mark = UiMenuParts.icon(DROP_ICON)) { dropToGround(target) })
        if (inScene) add(UiDropdownItem("$LANG.go_to".lang, mark = UiMenuParts.icon(GO_TO_ICON)) { goTo(target.uuid) })

        val favorite = isFavorite(target.uuid)
        add(
            UiDropdownItem(
                if (favorite) "$LANG.favorite_remove".lang else "$LANG.favorite_add".lang,
                mark = UiMenuParts.icon(FAVORITE_ICON),
                separatorBefore = true,
            ) { setFavorite(target.uuid, !favorite) })
        add(UiDropdownItem("$LANG.copy_id".lang, mark = UiMenuParts.icon(LINK_ICON)) { copyId(target.uuid) })
        add(
            UiDropdownItem(
                "$LANG.delete".lang,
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

    /**
     * Box, that every editor tool outlines and picks the object by.
     */
    fun bounds(target: WorldObjectEntity, partialTick: Float): AABB {
        val placement = resolveNodeWorldTransform(target, partialTick)
        val root = target.sceneObjectOrNull
        val bounds = root?.let {
            it.ensureModelsReady()
            it.calculateBounds()?.let { local -> buildNodeRenderBounds(local, placement) }
        }
        if (bounds == null) {
            val position = target.positionAt(partialTick)
            return target.boundingBox.move(position.x - target.x, position.y - target.y, position.z - target.z)
        }
        return bounds
    }

    /** Moves the object to where the gizmo left it. */
    internal fun applyGizmo(target: WorldObjectEntity, values: GizmoTransformValues) {
        if (target.sceneObjectOrNull?.let(SceneConstraintSolver::hasEffectiveConstraint) == true) return
        val root = target.sceneObjectOrNull?.localTransform ?: TrsTransformF()
        val orientation = (values.rotation * root.rotation.conjugate()).normed()
        val offset = root.translation.rotateBy(orientation)
        val next = WorldObjectTransform(
            position = Vector3d(
                values.translation.x.toDouble() - offset.x,
                values.translation.y.toDouble() - offset.y,
                values.translation.z.toDouble() - offset.z,
            ),
            orientation = orientation,
            localTransform = TrsTransformF().setCompositionOf(root.translation, root.rotation, values.scale),
        )
        place(target, next)
    }

    /** Clears the object's own rotation and scale, keeping its position in the world. */
    internal fun resetRotationAndScale(target: WorldObjectEntity) {
        if (target.sceneObjectOrNull?.let(SceneConstraintSolver::hasEffectiveConstraint) == true) return
        val before = WorldObjectHistory.capture(target)
        val offset = before.localTransform.translation.rotateBy(before.orientation)
        val worldOrigin = Vector3d(
            before.position.x + offset.x,
            before.position.y + offset.y,
            before.position.z + offset.z,
        )
        place(target, WorldObjectTransform(worldOrigin, TrsTransformF()))
        WorldObjectHistory.recordPose(target, before)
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

    internal fun place(target: WorldObjectEntity, transform: WorldObjectTransform) {
        target.placementRotation = transform.orientation
        target.snapPosition(transform.position.x, transform.position.y, transform.position.z)
        val validated = transform.localTransform.copyValidatedPoseTo(TrsTransformF()) ?: TrsTransformF()
        target.sceneObjectOrNull?.localTransform?.set(validated)
        target.onComponentsChanged()
        val sequence = AttachmentRegistry.attachments(target).nextSceneEditSequence()
        WorldObjectPosePacket(
            entityId = target.id,
            x = transform.position.x,
            y = transform.position.y,
            z = transform.position.z,
            orientation = transform.orientation.let { listOf(it.x, it.y, it.z, it.w) },
            rotation = listOf(validated.rotation.x, validated.rotation.y, validated.rotation.z, validated.rotation.w),
            scale = listOf(validated.scale.x, validated.scale.y, validated.scale.z),
            translation = listOf(validated.translation.x, validated.translation.y, validated.translation.z),
            sequence = sequence,
        ).send()
    }
}
