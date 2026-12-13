package ru.hollowhorizon.hollowengine.common.entities.objects

import net.minecraft.nbt.CompoundTag
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.Entity
import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.sync.EntityStateSync
import ru.hollowhorizon.hollowengine.common.entities.objects.registry.worldObjectsOrNull
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.literal
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import java.util.*

/** Stores the complete value needed to undo scene deletions and cross-entity branch operations. */
internal class WorldSceneUndo {
    private sealed interface UndoRecord

    private data class RemovedBranch(
        val worldObject: UUID,
        val parent: SceneAddress,
        val child: UUID,
        val visible: CompoundTag,
        val full: CompoundTag,
        val authored: ScenePrefab?,
    ) : UndoRecord

    private data class TransferredBranch(
        val sourceEntityUuid: UUID,
        val targetEntityUuid: UUID,
        val branchId: UUID,
        val sourceParent: SceneAddress,
        val sourceName: String,
        val sourceLocalPose: TrsTransformF,
        val targetParent: SceneAddress,
        val targetName: String,
        val targetLocalPose: TrsTransformF,
    ) : UndoRecord

    private data class ExtractedBranch(
        val sourceEntityUuid: UUID,
        var extractedEntityUuid: UUID,
        val branchId: UUID,
        val sourceParent: SceneAddress,
        val sourceName: String,
        val sourceLocalPose: TrsTransformF,
        val extractedName: String?,
        val extractedPlacement: SceneBranchTransfer.ExtractedPlacement,
    ) : UndoRecord

    data class BranchOpOutcome(
        val kind: WorldBranchOpKind,
        val sourceEntityId: Int,
        val targetEntityId: Int,
        val targetEntityUuid: UUID,
        val selectedBranchId: UUID?,
    )

    private val records = LinkedHashMap<UUID, UndoRecord>()

    private fun record(operation: UUID, entry: UndoRecord) {
        records.remove(operation)
        records[operation] = entry
        if (records.size > LIMIT) records.remove(records.keys.first())
    }

    internal fun applyBranch(
        entityUuid: UUID, root: SceneObject, edit: SceneEdit.Branch, operation: UUID, restore: Boolean,
    ): Boolean {
        if (restore) {
            val saved = records[operation] as? RemovedBranch ?: return false
            if (saved.worldObject != entityUuid || saved.parent != edit.target || saved.child != edit.id || saved.visible != edit.after || edit.before != null) return false
            val restored = saved.authored?.let { prefab ->
                val data = SceneTreeData.readPayload(saved.full)
                val tag = SceneTreeData.branchTag(data.name.orEmpty(), prefab.base, data.enabled ?: true, data.pose, prefab.ops)
                val doc = PrefabOpEditor.applySceneEdit(SceneWorldVariant.authored(root), root, edit.copy(after = tag))
                SceneWorldVariant.publish(doc)
            }
            if (!edit.copy(after = saved.full).applyTo(root)) return false
            if (saved.authored != null) root.worldVariant = restored
            records.remove(operation)
            return true
        }

        if (edit.after != null) return edit.applyTo(root, syncOnly = true)
        val visible = edit.before ?: return false
        val parent = root.resolveEditTarget(edit.target) ?: return false
        val child = parent.scene.resolve(SceneAddress(edit.id))?.takeIf { it.parent === parent } ?: return false
        if (child.editBranchData(syncOnly = true) != visible) return false
        val full = SceneTreeData.writeNode(child, ComponentProjection.TRANSFER)
        val authored = SceneWorldVariant.branch(root, child)
        try {
            child.remove()
        } catch (failure: Exception) {
            if (!child.isRemoved) throw failure
            HollowEngine.LOGGER.error("Scene branch {} was removed with lifecycle errors", edit.id, failure)
        }

        record(operation, RemovedBranch(entityUuid, edit.target, edit.id, visible, full, authored))
        return true
    }

    private fun transfer(
        operation: UUID,
        source: WorldObjectEntity,
        branchId: UUID,
        target: WorldObjectEntity,
        targetParent: SceneAddress,
    ): BranchOpOutcome? {
        val result = SceneBranchTransfer.transferBranch(
            sourceRoot = source.sceneObject,
            sourcePosition = source.positionAt(1f),
            branchId = branchId,
            targetRoot = target.sceneObject,
            targetPosition = target.positionAt(1f),
            targetParentAddress = targetParent,
        ) ?: return null
        markUpdated(source)
        markUpdated(target)
        record(
            operation,
            TransferredBranch(
                sourceEntityUuid = source.uuid,
                targetEntityUuid = target.uuid,
                branchId = result.branchId,
                sourceParent = result.sourceParent,
                sourceName = result.sourceName,
                sourceLocalPose = result.sourceLocalPose,
                targetParent = result.targetParent,
                targetName = result.targetName,
                targetLocalPose = result.targetLocalPose,
            ),
        )
        return BranchOpOutcome(WorldBranchOpKind.TRANSFER, source.id, target.id, target.uuid, branchId)
    }

    private fun extract(
        operation: UUID,
        source: WorldObjectEntity,
        branchId: UUID,
    ): BranchOpOutcome? {
        val level = source.level() as? ServerLevel ?: return null
        val created = WorldObjectEntity(level)
        val result = SceneBranchTransfer.extractBranch(
            sourceRoot = source.sceneObject,
            sourcePosition = source.positionAt(1f),
            branchId = branchId,
            extractedRoot = created.sceneObject,
            extractedUuid = created.uuid,
        ) ?: run {
            created.closeScene()
            return null
        }
        val extractedName = result.sourceName.takeIf(String::isNotBlank)
        val placement = result.extractedPlacement
        created.snapPosition(placement.position.x, placement.position.y, placement.position.z)
        extractedName?.let { created.customName = it.literal }
        if (!level.addFreshEntity(created)) {
            SceneBranchTransfer.restoreExtractedBranch(
                extractedRoot = created.sceneObject,
                extractedUuid = created.uuid,
                sourceRoot = source.sceneObject,
                sourceParentAddress = result.sourceParent,
                branchId = branchId,
                originalName = result.sourceName,
                originalLocalPose = result.sourceLocalPose,
            )
            created.closeScene()
            return null
        }
        markUpdated(source)
        markUpdated(created)
        record(
            operation,
            ExtractedBranch(
                sourceEntityUuid = source.uuid,
                extractedEntityUuid = created.uuid,
                branchId = result.branchId,
                sourceParent = result.sourceParent,
                sourceName = result.sourceName,
                sourceLocalPose = result.sourceLocalPose,
                extractedName = extractedName,
                extractedPlacement = SceneBranchTransfer.ExtractedPlacement(
                    position = Vector3d(placement.position),
                    localTransform = TrsTransformF().set(placement.localTransform),
                ),
            ),
        )
        return BranchOpOutcome(WorldBranchOpKind.EXTRACT, source.id, created.id, created.uuid, branchId)
    }

    private fun applyBranchOp(level: ServerLevel, operation: UUID, redo: Boolean): BranchOpOutcome? {
        return when (val saved = records[operation]) {
            is TransferredBranch -> applyTransferred(level, saved, redo)
            is ExtractedBranch -> applyExtracted(level, saved, redo)
            else -> null
        }
    }

    private fun applyTransferred(level: ServerLevel, saved: TransferredBranch, redo: Boolean): BranchOpOutcome? {
        val source = WorldObjects.find(level, saved.sourceEntityUuid)?.takeUnless { it.isRemoved } ?: return null
        val target = WorldObjects.find(level, saved.targetEntityUuid)?.takeUnless { it.isRemoved } ?: return null
        if (redo) {
            SceneBranchTransfer.transferBranch(
                sourceRoot = source.sceneObject,
                sourcePosition = source.positionAt(1f),
                branchId = saved.branchId,
                targetRoot = target.sceneObject,
                targetPosition = target.positionAt(1f),
                targetParentAddress = saved.targetParent,
                preferredName = saved.targetName,
                explicitLocalPose = saved.targetLocalPose,
            ) ?: return null
            markUpdated(source)
            markUpdated(target)
            return BranchOpOutcome(WorldBranchOpKind.TRANSFER, source.id, target.id, target.uuid, saved.branchId)
        }
        SceneBranchTransfer.transferBranch(
            sourceRoot = target.sceneObject,
            sourcePosition = target.positionAt(1f),
            branchId = saved.branchId,
            targetRoot = source.sceneObject,
            targetPosition = source.positionAt(1f),
            targetParentAddress = saved.sourceParent,
            preferredName = saved.sourceName,
            explicitLocalPose = saved.sourceLocalPose,
        ) ?: return null
        markUpdated(target)
        markUpdated(source)
        return BranchOpOutcome(WorldBranchOpKind.TRANSFER, target.id, source.id, source.uuid, saved.branchId)
    }

    private fun applyExtracted(level: ServerLevel, saved: ExtractedBranch, redo: Boolean): BranchOpOutcome? {
        val source = WorldObjects.find(level, saved.sourceEntityUuid)?.takeUnless { it.isRemoved } ?: return null
        if (!redo) {
            val extracted =
                WorldObjects.find(level, saved.extractedEntityUuid)?.takeUnless { it.isRemoved } ?: return null
            val restored = SceneBranchTransfer.restoreExtractedBranch(
                extractedRoot = extracted.sceneObject,
                extractedUuid = saved.extractedEntityUuid,
                sourceRoot = source.sceneObject,
                sourceParentAddress = saved.sourceParent,
                branchId = saved.branchId,
                originalName = saved.sourceName,
                originalLocalPose = saved.sourceLocalPose,
            )
            if (!restored) return null
            val extractedId = extracted.id
            extracted.remove(Entity.RemovalReason.DISCARDED)
            markUpdated(source)
            return BranchOpOutcome(WorldBranchOpKind.EXTRACT, extractedId, source.id, source.uuid, saved.branchId)
        }

        val recreated = WorldObjectEntity(level)
        if (WorldObjects.find(level, saved.extractedEntityUuid) == null &&
            level.server.worldObjectsOrNull?.get(saved.extractedEntityUuid) == null
        ) {
            recreated.uuid = saved.extractedEntityUuid
        } else {
            saved.extractedEntityUuid = recreated.uuid
        }
        val result = SceneBranchTransfer.extractBranch(
            sourceRoot = source.sceneObject,
            sourcePosition = source.positionAt(1f),
            branchId = saved.branchId,
            extractedRoot = recreated.sceneObject,
            extractedUuid = recreated.uuid,
        ) ?: run {
            recreated.closeScene()
            return null
        }
        val placement = saved.extractedPlacement
        recreated.snapPosition(placement.position.x, placement.position.y, placement.position.z)
        recreated.sceneObject.persistedTransform.set(placement.localTransform)
        saved.extractedName?.let { recreated.customName = it.literal }
        if (!level.addFreshEntity(recreated)) {
            SceneBranchTransfer.restoreExtractedBranch(
                extractedRoot = recreated.sceneObject,
                extractedUuid = recreated.uuid,
                sourceRoot = source.sceneObject,
                sourceParentAddress = result.sourceParent,
                branchId = saved.branchId,
                originalName = result.sourceName,
                originalLocalPose = result.sourceLocalPose,
            )
            recreated.closeScene()
            return null
        }
        markUpdated(source)
        markUpdated(recreated)
        return BranchOpOutcome(WorldBranchOpKind.EXTRACT, source.id, recreated.id, recreated.uuid, saved.branchId)
    }

    private fun markUpdated(entity: WorldObjectEntity) {
        EntityStateSync.markDirty(entity)
        entity.onComponentsChanged()
    }

    companion object {
        const val LIMIT = 200

        private fun historyOf(player: ServerPlayer): WorldSceneUndo =
            AttachmentRegistry.attachments(player).runtime.getOrPut(this, ::WorldSceneUndo)

        fun apply(
            player: ServerPlayer,
            entityUuid: UUID,
            root: SceneObject,
            edit: SceneEdit,
            operation: UUID?,
            restore: Boolean,
        ): Boolean {
            if (restore) {
                if (edit !is SceneEdit.Branch || operation == null) return false
                return historyOf(player).applyBranch(entityUuid, root, edit, operation, true)
            }
            return SceneWorldVariant.edit(root, edit, syncOnly = true) {
                if (edit is SceneEdit.Branch) {
                    operation != null && historyOf(player).applyBranch(entityUuid, root, edit, operation, false)
                } else edit.applyTo(root, syncOnly = true)
            }
        }

        fun transfer(
            player: ServerPlayer,
            operation: UUID,
            source: WorldObjectEntity,
            branchId: UUID,
            target: WorldObjectEntity,
            targetParent: SceneAddress,
        ): BranchOpOutcome? = historyOf(player).transfer(operation, source, branchId, target, targetParent)

        fun extract(
            player: ServerPlayer,
            operation: UUID,
            source: WorldObjectEntity,
            branchId: UUID,
        ): BranchOpOutcome? = historyOf(player).extract(operation, source, branchId)

        fun applyBranchOp(
            player: ServerPlayer,
            operation: UUID,
            redo: Boolean,
        ): BranchOpOutcome? = historyOf(player).applyBranchOp(player.serverLevel(), operation, redo)
    }
}
