package ru.hollowhorizon.hollowengine.common.entities.objects

import net.minecraft.nbt.CompoundTag
import net.minecraft.server.level.ServerPlayer
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.scene.*
import java.util.*

/** Stores the complete value needed to reverse a deletion, scoped to the editing player. */
internal class WorldSceneUndo {
    private data class RemovedBranch(
        val worldObject: UUID,
        val parent: SceneAddress,
        val child: UUID,
        val visible: CompoundTag,
        val full: CompoundTag,
    )

    private val removals = LinkedHashMap<UUID, RemovedBranch>()

    internal fun applyBranch(
        entityUuid: UUID, root: SceneObject, edit: SceneEdit.Branch, operation: UUID, restore: Boolean,
    ): Boolean {
        if (restore) {
            val saved = removals[operation] ?: return false
            if (saved.worldObject != entityUuid || saved.parent != edit.target || saved.child != edit.id || saved.visible != edit.after || edit.before != null) return false
            if (!edit.copy(after = saved.full).applyTo(root)) return false
            removals.remove(operation)
            return true
        }

        if (edit.after != null) return edit.applyTo(root, syncOnly = true)
        val visible = edit.before ?: return false
        val parent = root.resolveEditTarget(edit.target) ?: return false
        val child = parent.scene.resolve(SceneAddress(edit.id))?.takeIf { it.parent === parent } ?: return false
        if (child.isModelMount || child.editBranchData(syncOnly = true) != visible) return false
        val full = child.editBranchData(syncOnly = false)
        try {
            child.remove()
        } catch (failure: Exception) {
            if (!child.isRemoved) throw failure
            HollowEngine.LOGGER.error("Scene branch {} was removed with lifecycle errors", edit.id, failure)
        }

        removals.remove(operation)
        removals[operation] = RemovedBranch(entityUuid, edit.target, edit.id, visible, full)
        if (removals.size > LIMIT) removals.remove(removals.keys.first())
        return true
    }

    companion object {
        const val LIMIT = 200

        fun apply(
            player: ServerPlayer,
            entityUuid: UUID,
            root: SceneObject,
            edit: SceneEdit,
            operation: UUID?,
            restore: Boolean,
        ): Boolean {
            if (edit is SceneEdit.Branch) {
                val token = operation ?: return false
                val history = AttachmentRegistry.attachments(player).runtime.getOrPut(this, ::WorldSceneUndo)
                return history.applyBranch(entityUuid, root, edit, token, restore)
            }
            return !restore && edit.applyTo(root, syncOnly = true)
        }
    }
}
