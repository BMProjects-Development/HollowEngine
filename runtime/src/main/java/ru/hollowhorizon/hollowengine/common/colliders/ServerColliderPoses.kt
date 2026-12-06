package ru.hollowhorizon.hollowengine.common.colliders

import net.minecraft.world.entity.Entity
import net.minecraft.world.level.Level
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.colliders.ServerColliderPoses.HISTORY_TICKS
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.level.LevelEvent
import ru.hollowhorizon.hollowengine.common.events.tick.TickEvent
import ru.hollowhorizon.hollowengine.common.models.ServerModelArmature
import ru.hollowhorizon.hollowengine.common.models.activeAnimatorAssetFor
import ru.hollowhorizon.hollowengine.common.models.activeAnimatorTargets
import ru.hollowhorizon.hollowengine.common.models.hasActiveAnimators
import ru.hollowhorizon.hollowengine.common.scene.SceneConstraintSolver
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.sceneModels
import java.util.Collections
import java.util.IdentityHashMap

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
        poseBeforeRead = ::poseModels,
    )

    private fun shouldTrackEntity(entity: Entity, root: SceneObject): Boolean =
        root.hasActiveColliders() ||
            root.hasActiveAnimators() ||
            SceneConstraintSolver.needsEvaluation(root) ||
            entity.sceneModels().any { ServerColliderAssets.runsOnServer(it.model) }

    private fun poseModels(
        entity: Entity,
        root: SceneObject,
        drivers: MutableMap<SceneObject, ServerModelPoseDriver>,
    ) {
        val models = entity.sceneModels()
        val activeOwners = Collections.newSetFromMap(IdentityHashMap<SceneObject, Boolean>())
        val requests = ArrayList<ServerPoseRequest>(models.size)
        for (ref in models) {
            activeOwners.add(ref.owner)
            val instance = ServerModelArmature.ofRoot(ref.owner)?.ensureMounted() ?: continue
            val driver = drivers.getOrPut(ref.owner) { ServerModelPoseDriver() }
            val baseAnimator = root.activeAnimatorAssetFor(ref.owner)?.let(ServerColliderAssets::animatorById)
                ?: ServerColliderAssets.animatorOf(ref.model)
            requests += ServerPoseRequest(
                driver = driver,
                entity = entity,
                root = root,
                modelRoot = ref.owner,
                instance = instance,
                baseAnimatorSpec = baseAnimator,
            )
        }
        for (target in root.activeAnimatorTargets()) {
            if (!activeOwners.add(target)) continue
            val driver = drivers.getOrPut(target) { ServerModelPoseDriver() }
            val baseAnimator = root.activeAnimatorAssetFor(target)?.let(ServerColliderAssets::animatorById)
            requests += ServerPoseRequest(
                driver = driver,
                entity = entity,
                root = root,
                modelRoot = target,
                instance = null,
                baseAnimatorSpec = baseAnimator,
            )
        }
        val iterator = drivers.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key !in activeOwners) {
                entry.value.reset()
                iterator.remove()
            }
        }
        ServerScenePosePhaser.poseScene(root, requests, entity.level().gameTime)
    }

    /** The entities of each level with colliders, and those whose colliders act on bodies, as of the last tick. */
    private val hosts = HashMap<Level, List<ColliderHost>>()
    private val physical = HashMap<Level, List<PosedHost>>()

    /** The colliders of [entity] as of the last tick, placed now if it has none yet. */
    fun current(entity: Entity): List<EntityCollider> = recent(entity).firstOrNull().orEmpty()

    /** The colliders of [entity] over the last ticks, newest first. */
    fun recent(entity: Entity): List<List<EntityCollider>> =
        if (entity.level().isClientSide) emptyList() else tracks.track(entity)?.history.orEmpty()

    /** All collider specs across [entity]'s models and standalone scene objects. */
    fun specs(entity: Entity): List<Pair<String?, Collider>> =
        entity.sceneObjectOrNull?.collectSceneColliderSpecs().orEmpty()

    internal fun hostsIn(level: Level): List<ColliderHost> = hosts[level].orEmpty()

    internal fun physicalIn(level: Level): List<PosedHost> = physical[level].orEmpty()

    /** Lets go of [level], which is closing: what is kept here holds its entities, and they hold it. */
    internal fun forget(level: Level) {
        hosts.remove(level)
        physical.remove(level)
        ColliderTouches.forget(level)
        ColliderPathObstacles.forget(level)
    }

    internal fun tick(level: Level, entities: List<Entity>) {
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
        AttachmentRegistry.forEachSceneRoot(level) { entity, _ -> entities += entity }
        ServerColliderPoses.tick(level, entities)
        ColliderPathObstacles.update(level, entities)
    }
}

@SubscribeEvent
fun onColliderLevelUnload(event: LevelEvent.Unload) {
    EntityColliders.forget(event.level)
    if (!event.level.isClientSide) ServerColliderPoses.forget(event.level)
}
