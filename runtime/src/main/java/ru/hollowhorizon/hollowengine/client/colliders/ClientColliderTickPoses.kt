package ru.hollowhorizon.hollowengine.client.colliders

import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.AABB
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.fillAnimationVariables
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.scene.SceneAnimators
import ru.hollowhorizon.hollowengine.client.scene.SceneMontages
import ru.hollowhorizon.hollowengine.client.scene.activeModelMounts
import ru.hollowhorizon.hollowengine.client.scene.ensureModelsReady
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.colliders.*
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjects
import ru.hollowhorizon.hollowengine.common.models.hasActiveMontages
import ru.hollowhorizon.hollowengine.common.scene.SceneObject

/**
 * The colliders of entities on this client, sampled tick by tick directly from the live [SceneObject] hierarchy.
 */
object ClientColliderTickPoses {
    /** This tick and the one before: what a collider's motion is measured between, and what a frame lies between. */
    private const val HISTORY_TICKS = 2

    private val clientEvalContext = AnimatorEvaluationContext()
    private val tracks = ColliderPoseTracks(
        HISTORY_TICKS,
        shouldTrack = { _, root -> root.hasActiveColliders() || root.hasActiveMontages() },
        poseBeforeRead = ::poseClientModels,
    )

    /** The entities whose colliders act on bodies, as of the last tick. */
    var physical: List<PosedHost> = emptyList()
        private set

    /** The entities with colliders, around where the last tick put them. */
    var hosts: List<ColliderHost> = emptyList()
        private set

    fun recent(entity: Entity): List<List<EntityCollider>> =
        if (isPhysical(entity)) tracks.track(entity)?.history.orEmpty() else emptyList()

    /** The colliders of [entity] where the frame being drawn shows it. */
    fun now(entity: Entity): List<EntityCollider> =
        at(entity, Minecraft.getInstance().timer.getGameTimeDeltaPartialTick(false))

    fun at(entity: Entity, partialTick: Float): List<EntityCollider> {
        val history = tracks.track(entity)?.history ?: return emptyList()
        val now = history.firstOrNull() ?: return emptyList()
        val previousList = history.getOrNull(1) ?: return now
        val before = HashMap<Triple<String?, String, Int>, EntityCollider>(previousList.size)
        val prevCounts = HashMap<Pair<String?, String>, Int>(previousList.size)
        for (collider in previousList) {
            val key = collider.bone to collider.name
            val index = prevCounts[key] ?: 0
            prevCounts[key] = index + 1
            before[Triple(collider.bone, collider.name, index)] = collider
        }
        val nowCounts = HashMap<Pair<String?, String>, Int>(now.size)
        return now.map { collider ->
            val key = collider.bone to collider.name
            val index = nowCounts[key] ?: 0
            nowCounts[key] = index + 1
            val previous = before[Triple(collider.bone, collider.name, index)] ?: return@map collider
            EntityCollider(
                collider.name,
                collider.bone,
                collider.spec,
                previous.volume.lerp(collider.volume, partialTick.toDouble())
            )
        }
    }

    fun tick(level: ClientLevel?) {
        val entities = level?.let {
            (AttachmentRegistry.entitySnapshots(it).map { entry -> entry.first } + WorldObjects.all(it)).distinct()
        }.orEmpty()
        val posed =
            entities.filter { EntityColliders.hasTargets(it) { true } || it.sceneObjectOrNull?.hasActiveMontages() == true }
                .mapNotNull { entity -> tracks.track(entity, advance = true)?.let { entity to it } }
        physical = posed.filter { (entity, _) -> isPhysical(entity) }
            .mapNotNull { (entity, track) -> PosedHost.of(entity, track.history) }
        hosts = posed.mapNotNull { (entity, track) ->
            val now = track.history.firstOrNull()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            ColliderHost(entity, now.map { it.volume.bounds }.reduce(AABB::minmax))
        }
    }

    private fun isPhysical(entity: Entity): Boolean = EntityColliders.hasTargets(entity, ColliderModes::isPhysical)

    private fun poseClientModels(
        entity: Entity,
        root: SceneObject,
        @Suppress("UNUSED_PARAMETER") unused: MutableMap<SceneObject, ServerModelPoseDriver>,
    ) {
        val gameTime = entity.level().gameTime
        root.ensureModelsReady()
        for (mount in root.activeModelMounts()) {
            val animator = SceneAnimators.animatorFor(mount)
            if (animator != null) {
                if (!mount.poseDriver.hasPose) {
                    fillAnimationVariables(clientEvalContext, entity, 0f, gameTime)
                    clientEvalContext.modelToWorld = resolveNodeWorldTransform(entity, 0f)
                    animator.advance(clientEvalContext)
                }
                continue
            }
            if (!mount.poseDriver.hasPose || mount.poseDriver.posePeriod != gameTime) {
                mount.poseDriver.posePeriod = gameTime
                SceneMontages.syncMount(mount)
                mount.poseDriver.animator.configure(HollowModelManager.animatorOf(mount.location))
                fillAnimationVariables(clientEvalContext, entity, 0f, gameTime)
                clientEvalContext.modelToWorld = resolveNodeWorldTransform(entity, 0f)
                val nextFrame = if (mount.poseDriver.posedFrame == TickHandler.renderFrame) {
                    TickHandler.renderFrame + 1L
                } else {
                    TickHandler.renderFrame
                }
                mount.poseDriver.update(mount, clientEvalContext, nextFrame)
            }
        }
    }
}
