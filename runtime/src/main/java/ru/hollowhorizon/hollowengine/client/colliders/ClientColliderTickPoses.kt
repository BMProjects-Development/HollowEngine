package ru.hollowhorizon.hollowengine.client.colliders

import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.AABB
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.fillAnimationVariables
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.scene.*
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.colliders.*
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjects
import ru.hollowhorizon.hollowengine.common.models.hasActiveAnimators
import ru.hollowhorizon.hollowengine.common.scene.SceneConstraintSolver
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import java.util.*

/**
 * The colliders of entities on this client, sampled tick by tick directly from the live [SceneObject] hierarchy.
 */
object ClientColliderTickPoses {
    /** This tick and the one before: what a collider's motion is measured between, and what a frame lies between. */
    private const val HISTORY_TICKS = 2

    private val tracks = ColliderPoseTracks(
        HISTORY_TICKS,
        shouldTrack = { _, root ->
            root.hasActiveColliders() || root.hasActiveAnimators() || SceneConstraintSolver.needsEvaluation(root)
        },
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
            (AttachmentRegistry.entitiesWithScene(it) + WorldObjects.all(it)).distinct()
        }.orEmpty()
        val posed = entities.filter {
            EntityColliders.hasTargets(it) { true } || it.sceneObjectOrNull?.hasActiveAnimators() == true || it.sceneObjectOrNull?.let(
                SceneConstraintSolver::needsEvaluation
            ) == true
        }.mapNotNull { entity -> tracks.track(entity, advance = true)?.let { entity to it } }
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

        val mounts = root.activeModelMounts()
        val animators = root.scene.sceneAnimators?.active?.toList().orEmpty()
        val seenDrivers = Collections.newSetFromMap(IdentityHashMap<ScenePoseDriver, Boolean>())
        val targets = ArrayList<TickPoseTarget>(mounts.size + animators.size)

        for (mount in mounts) {
            mount.syncBindings()
            val driver = mount.poseDriver
            val animator = mount.activeAnimator()
            if (animator != null) {
                animator.preparePipeline(mount)
            } else {
                driver.animator.configure(HollowModelManager.animatorOf(mount.location))
            }
            if (!seenDrivers.add(driver)) continue
            targets += TickPoseTarget(mount.sceneRoot, driver, mount)
        }

        for (animator in animators) {
            val target = animator.preparePipeline() ?: continue
            val driver = target.poseDriver()
            if (!seenDrivers.add(driver)) continue
            targets += TickPoseTarget(target, driver, mount = null)
        }

        val worldTransform = resolveNodeWorldTransform(entity, 0f)
        poseClientTickScene(root, targets, gameTime) {
            AnimatorEvaluationContext().also {
                fillAnimationVariables(it, entity, 0f, gameTime)
                it.modelToWorld = worldTransform
            }
        }
    }

    /**
     * Poses all client collider targets strictly gated by [gameTime] (never skipped because `renderFrame` did not
     * advance between ticks) while leaving render-frame bookkeeping (`posedFrame`) untouched.
     */
    internal fun poseClientTickScene(
        root: SceneObject,
        targets: List<TickPoseTarget>,
        gameTime: Long,
        makeContext: () -> AnimatorEvaluationContext,
    ) {
        if (targets.isEmpty()) {
            if (SceneConstraintSolver.needsEvaluation(root)) {
                ScenePosePhaser.poseScene(root, emptyList(), Long.MIN_VALUE)
            }
            return
        }

        val anyNeedsPose = targets.any { entry -> !entry.driver.hasPose || entry.driver.posedTick != gameTime }
        if (!anyNeedsPose) return

        val requests = targets.map { entry ->
            entry.driver.posedTick = gameTime
            ScenePoseRequest(
                root = entry.root,
                driver = entry.driver,
                context = makeContext(),
                mount = entry.mount,
                force = true,
                updateRenderFrame = false,
            )
        }
        ScenePosePhaser.poseScene(root, requests, frame = Long.MIN_VALUE, evaluatePlainSceneWhenEmpty = false)
    }

    internal data class TickPoseTarget(
        val root: SceneObject,
        val driver: ScenePoseDriver,
        val mount: ClientModelMount?,
    )
}
