package ru.hollowhorizon.hollowengine.common.colliders

import net.minecraft.world.entity.Entity
import net.minecraft.world.level.Level
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.fillAnimationVariables
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneOrNull
import ru.hollowhorizon.hollowengine.common.colliders.ServerColliderPoses.HISTORY_TICKS
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.level.LevelEvent
import ru.hollowhorizon.hollowengine.common.events.tick.TickEvent
import ru.hollowhorizon.hollowengine.common.models.hasActiveAnimators
import ru.hollowhorizon.hollowengine.common.scene.SceneConstraintSolver
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.SceneSimulationStep
import ru.hollowhorizon.hollowengine.common.scene.TickSceneMovement
import ru.hollowhorizon.hollowengine.common.models.IkChain
import ru.hollowhorizon.hollowengine.common.scene.freePlacement
import ru.hollowhorizon.hollowengine.common.scene.pose.ScenePoseEngine
import ru.hollowhorizon.hollowengine.common.scene.sceneModels

/**
 * Where the colliders of every entity are on the server, tick by tick.
 *
 * The server evaluates animation directly onto the entity's [SceneObject] hierarchy, so animated bones and
 * colliders live in the same scene structure as on the client and keep the last [HISTORY_TICKS] ticks for
 * lag-compensated hit verification.
 */
object ServerColliderPoses {
    const val HISTORY_TICKS = 10

    private val tracks = ColliderPoseTracks(
        HISTORY_TICKS,
        shouldTrack = ::shouldTrackEntity,
        poseBeforeRead = null,
    )

    private fun shouldTrackEntity(entity: Entity, root: SceneObject): Boolean =
        root.hasActiveColliders() || root.hasActiveAnimators() || SceneConstraintSolver.hasActiveConstraints(root) ||
                entity.sceneModels().any { ServerColliderAssets.runsOnServer(it.model) }

    private fun poseModels(entities: List<Entity>) {
        val owners = linkedMapOf<Scene, Entity>()
        for (entity in entities) {
            val scene = entity.sceneOrNull ?: continue
            if ((scene.context.movement as? TickSceneMovement)?.staged == true) continue
            if ((scene.context.movement as? TickSceneMovement)?.pending != null || scene.freePlacement != null ||
                scene.activeBindings(IkChain::class).isNotEmpty() || SceneConstraintSolver.hasActiveConstraints(scene) ||
                scene.children.any { shouldTrackEntity(entity, it) }) owners[scene] = entity
        }
        if (owners.isEmpty()) return
        val step = SceneSimulationStep()
        ScenePoseEngine.evaluateAll(owners.keys, simulation = step) { scene, _ ->
            val entity = owners.getValue(scene)
            AnimatorEvaluationContext().also {
                fillAnimationVariables(it, entity, 1f, entity.level().gameTime)
                it.motionFrame = step.frame(scene)
                it.modelToWorld = resolveNodeWorldTransform(entity, 1f)
            }
        }
    }

    private val hosts = HashMap<Level, List<ColliderHost>>()
    private val physical = HashMap<Level, List<PosedHost>>()

    /** The colliders of [entity] as of the last tick, placed now if it has none yet. */
    fun current(entity: Entity): List<EntityCollider> = recent(entity).firstOrNull().orEmpty()

    /** The colliders of [entity] over the last ticks, newest first. */
    fun recent(entity: Entity): List<List<EntityCollider>> =
        if (entity.level().isClientSide) emptyList() else tracks.track(entity)?.history.orEmpty()

    /** All collider specs across [entity]'s models and standalone scene objects. */
    fun specs(entity: Entity): List<Pair<String?, Collider>> =
        entity.sceneOrNull?.children?.flatMap { it.collectSceneColliderSpecs() }.orEmpty()

    internal fun hostsIn(level: Level): List<ColliderHost> = hosts[level].orEmpty()

    internal fun physicalIn(level: Level): List<PosedHost> = physical[level].orEmpty()

    internal fun forget(level: Level) {
        hosts.remove(level)
        physical.remove(level)
        ColliderTouches.forget(level)
        ColliderPathObstacles.forget(level)
    }

    internal fun tick(level: Level, entities: List<Entity>) {
        poseModels(entities)
        val posed = entities.mapNotNull { entity -> tracks.track(entity, advance = true)?.let { entity to it } }
        hosts[level] = posed.mapNotNull { (entity, track) -> track.bounds?.let { ColliderHost(entity, it) } }
        physical[level] = posed.mapNotNull { (entity, track) -> PosedHost.of(entity, track.history) }
        ColliderTouches.post(level, posed.map { (entity, track) -> entity to track.history })
    }
}

@SubscribeEvent
fun onColliderServerTick(event: TickEvent.Server) {
    event.server.allLevels.forEach { level ->
        val entities = ArrayList<Entity>()
        AttachmentRegistry.forEachScene(level) { entity, _ -> entities += entity }
        ServerColliderPoses.tick(level, entities)
        ColliderPathObstacles.update(level, entities)
    }
}

@SubscribeEvent
fun onColliderLevelUnload(event: LevelEvent.Unload) {
    EntityColliders.forget(event.level)
    if (!event.level.isClientSide) ServerColliderPoses.forget(event.level)
}
