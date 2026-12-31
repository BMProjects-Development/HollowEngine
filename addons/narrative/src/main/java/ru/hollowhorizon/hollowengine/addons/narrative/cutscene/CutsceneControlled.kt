package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.events.ServerEvent
import ru.hollowhorizon.hollowengine.common.events.factory.EventHandler
import ru.hollowhorizon.hollowengine.common.npcs.actions.NpcActionController
import ru.hollowhorizon.hollowengine.common.npcs.actions.NpcActionOwner
import ru.hollowhorizon.hollowengine.common.npcs.actions.NpcActionPriority
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.extension
import ru.hollowhorizon.hollowengine.common.scene.extensionOrNull
import java.util.UUID

/** Server-side, transient ownership. A reference used only for observation has no owner. */
class CutsceneControlled internal constructor() {
    var runId: UUID? = null
        private set

    internal fun acquire(id: UUID) {
        check(runId == null) { "Cutscene participant is already in use" }
        runId = id
    }

    internal fun release(id: UUID) {
        if (runId == id) runId = null
    }
}

val Scene.cutsceneRunId: UUID? get() = extensionOrNull<CutsceneControlled>()?.runId

/** Reevaluate autonomous work against the current world after the run has released the cast. */
class CutsceneParticipantReleased(val scene: Scene, val runId: UUID) : ServerEvent {
    companion object : EventHandler<CutsceneParticipantReleased>()
}

/** Lives across animation plan rebuilds. Only changing bodies surrender their channels on a chunk transition. */
internal class CutsceneControl : AutoCloseable {
    val id: UUID = UUID.randomUUID()
    val owner = NpcActionOwner(NpcActionPriority.CUTSCENE)
    private class Claim(val state: CutsceneControlled, val actions: NpcActionController?)
    private val held = linkedMapOf<Scene, Claim>()

    fun validate(next: Map<Scene, NpcActionController?>, previous: CutsceneControl? = null) {
        for ((scene, actions) in next) {
            require(!scene.isClosed && scene.context.side == LogicalSide.SERVER)
            val current = scene.cutsceneRunId
            require(current == null || current == id || current == previous?.id) { "Cutscene participant is already in use" }
            require(actions == null || actions.canTakeControl(owner) || actions.controlledBy(owner) ||
                previous != null && actions.controlledBy(previous.owner)) { "NPC actions are already controlled" }
        }
    }

    fun bind(next: Map<Scene, NpcActionController?>) {
        validate(next)
        for (scene in held.keys - next.keys) release(scene)
        for ((scene, actions) in next) {
            if (scene in held) continue
            val state = scene.extension(::CutsceneControlled)
            state.acquire(id)
            held[scene] = Claim(state, actions)
            actions?.takeControl(owner)
        }
    }

    private fun release(scene: Scene) {
        val claim = held.remove(scene) ?: return
        claim.state.release(id)
        claim.actions?.release(owner)
    }

    override fun close() {
        val released = held.keys.toList()
        for (scene in released) release(scene)
        for (scene in released) {
            if (scene.isClosed || scene.cutsceneRunId != null) continue
            try {
                CutsceneParticipantReleased.post(CutsceneParticipantReleased(scene, id))
            } catch (failure: Exception) {
                HollowEngine.LOGGER.error("Failed to resume participant after cutscene {}", id, failure)
            }
        }
    }
}
