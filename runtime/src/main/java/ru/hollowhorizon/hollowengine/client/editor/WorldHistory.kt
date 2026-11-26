package ru.hollowhorizon.hollowengine.client.editor

import ru.hollowhorizon.hollowengine.client.history.UndoHistory
import ru.hollowhorizon.hollowengine.client.history.UndoOwner
import ru.hollowhorizon.hollowengine.client.history.UndoStep
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldSceneUndo
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.level.LevelEvent

/**
 * Everything edited in the world, in the order it was done: an object moved by the gizmo, a bone posed,
 * a branch transferred or extracted, or something attached to a scene object.
 */
@ClientOnly
internal object WorldHistory : UndoOwner {
    override val history = UndoHistory(WorldSceneUndo.LIMIT)

    /** Remembers [step], done to the entity [entityId]. */
    fun record(entityId: Int, step: UndoStep, mergeKey: String? = null) = record(setOf(entityId), step, mergeKey)

    /** Remembers [step], affecting every entity in [entityIds]. */
    fun record(entityIds: Set<Int>, step: UndoStep, mergeKey: String? = null) =
        history.record(EntityStep(entityIds, step), mergeKey)

    /** Drops the steps touching [entityId]: something else changed it, and taking them back would undo that too. */
    fun forget(entityId: Int) = history.removeAll { it is EntityStep && entityId in it.entityIds }

    @SubscribeEvent
    fun onLevelUnload(event: LevelEvent.Unload) {
        if (event.level.isClientSide) history.clear()
    }

    private class EntityStep(val entityIds: Set<Int>, private val step: UndoStep) : UndoStep by step {
        override fun merge(next: UndoStep): UndoStep? {
            if (next !is EntityStep || next.entityIds != entityIds) return null
            return step.merge(next.step)?.let { EntityStep(entityIds, it) }
        }
    }
}
