package ru.hollowhorizon.hollowengine.client.editor

import net.minecraft.client.Minecraft
import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.history.UndoStep
import ru.hollowhorizon.hollowengine.common.entities.objects.UndoWorldBranchOpPacket
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldBranchOpKind
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldBranchOpResultPacket
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.scene.hasSamePoseAs
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import java.util.UUID

internal data class WorldObjectTransform(
    val position: Vector3d,
    val localTransform: TrsTransformF,
    val orientation: QuatF = QuatF.IDENTITY,
) {
    fun copyOf(): WorldObjectTransform = WorldObjectTransform(Vector3d(position), TrsTransformF().set(localTransform), orientation)
}

/** The steps world objects themselves leave in [WorldHistory]: moving them or transferring/extracting branches. */
@ClientOnly
internal object WorldObjectHistory {
    private val MOVE = UndoLabel("${UndoLabel.LANG}.world.move")
    private val TRANSFER_BRANCH = UndoLabel("${UndoLabel.LANG}.world.transfer_branch")
    private val EXTRACT_BRANCH = UndoLabel("${UndoLabel.LANG}.world.extract_branch")

    /** The object the gizmo holds and where it was when the drag began, so letting go makes one step of it. */
    private var gizmoStart: Pair<Int, WorldObjectTransform>? = null

    fun beginGizmo(target: WorldObjectEntity) {
        gizmoStart = target.id to capture(target)
    }

    fun finishGizmo(target: WorldObjectEntity) {
        val (id, before) = gizmoStart ?: return
        gizmoStart = null
        if (id == target.id) recordPose(target, before)
    }

    /** Records that [target] was moved from [before] to where it is now. */
    fun recordPose(target: WorldObjectEntity, before: WorldObjectTransform) {
        val after = capture(target)
        if (same(before, after)) return
        WorldHistory.record(target.id, PoseStep(target.id, before.copyOf(), after.copyOf()))
    }

    fun recordBranchOp(result: WorldBranchOpResultPacket) {
        val label = when (result.kind) {
            WorldBranchOpKind.TRANSFER -> TRANSFER_BRANCH
            WorldBranchOpKind.EXTRACT -> EXTRACT_BRANCH
        }
        WorldHistory.record(
            setOf(result.sourceEntityId, result.targetEntityId),
            BranchOpStep(result.operationId, label),
        )
    }

    private class PoseStep(
        val entityId: Int,
        val before: WorldObjectTransform,
        val after: WorldObjectTransform,
    ) : UndoStep {
        override val label get() = MOVE

        override fun undo(): Boolean = place(before)

        override fun redo(): Boolean = place(after)

        private fun place(transform: WorldObjectTransform): Boolean {
            val target = objectOf(entityId) ?: return false
            WorldObjectEditing.place(target, transform.copyOf())
            WorldObjectEditing.refreshInspector(target)
            return true
        }
    }

    private class BranchOpStep(private val operationId: UUID, override val label: UndoLabel) : UndoStep {
        override fun undo(): Boolean {
            Minecraft.getInstance().level ?: return false
            UndoWorldBranchOpPacket(operationId, redo = false).send()
            return true
        }

        override fun redo(): Boolean {
            Minecraft.getInstance().level ?: return false
            UndoWorldBranchOpPacket(operationId, redo = true).send()
            return true
        }
    }

    private fun objectOf(entityId: Int): WorldObjectEntity? =
        Minecraft.getInstance().level?.getEntity(entityId) as? WorldObjectEntity

    fun capture(target: WorldObjectEntity): WorldObjectTransform = WorldObjectTransform(
        position = target.positionAt(1f),
        orientation = target.placementRotation,
        localTransform = TrsTransformF().also { targetTransform ->
            target.sceneObjectOrNull?.localTransform?.let(targetTransform::set)
        },
    )

    private fun same(a: WorldObjectTransform, b: WorldObjectTransform): Boolean =
        a.position == b.position && a.orientation == b.orientation && a.localTransform.hasSamePoseAs(b.localTransform)
}
