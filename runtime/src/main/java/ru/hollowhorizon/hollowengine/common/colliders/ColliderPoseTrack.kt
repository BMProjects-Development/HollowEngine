package ru.hollowhorizon.hollowengine.common.colliders

import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.AABB
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneOrNull
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneObject

/**
 * Tick-by-tick collider history for one entity read directly from its live [SceneObject] hierarchy.
 */
internal class EntityColliderTrack(
    private val historyTicks: Int,
    private val poseBeforeRead: (Entity, Scene) -> Unit,
) : AutoCloseable {
    private var posedAt = Long.MIN_VALUE

    val history = ArrayDeque<List<EntityCollider>>()

    /** Everything the colliders cover this tick, or null when the entity has none. */
    var bounds: AABB? = null
        private set

    fun advance(entity: Entity, pose: Boolean) {
        val now = entity.level().gameTime
        if (posedAt == now && history.isNotEmpty()) return
        if (posedAt == Long.MIN_VALUE) history.clear()
        if (pose) posedAt = now

        val scene = entity.sceneOrNull ?: return
        if (pose) poseBeforeRead(entity, scene)
        val matrix = hostLinearMatrix(entity, 1f)
        val origin = hostPosition(entity, 1f)
        val combined = scene.children.flatMap { it.placeSceneColliders(matrix, origin) }
        val placed = applyOverrides(entity, combined)
        bounds = placed.map { it.volume.bounds }.reduceOrNull(AABB::minmax)
        history.addFirst(placed)
        while (history.size > historyTicks) history.removeLast()
    }

    override fun close() {
        history.clear()
        bounds = null
    }
}

/**
 * An [EntityColliderTrack] per entity, kept in its runtime attachments while it holds active colliders or animations.
 */
internal class ColliderPoseTracks(
    private val historyTicks: Int,
    private val shouldTrack: (entity: Entity, root: SceneObject) -> Boolean,
    private val poseBeforeRead: (Entity, Scene) -> Unit,
    private val poseOnRead: Boolean = true,
) {
    /**
     * The track of [entity], or null when nothing in its scene needs posing or collision history.
     * Only the tick poses it again with [advance]: callers asking mid-tick see the last recorded poses.
     */
    fun track(entity: Entity, advance: Boolean = false): EntityColliderTrack? {
        val scene = entity.sceneOrNull
        val existingRuntime = AttachmentRegistry.attachmentsOrNull(entity)?.runtime
        if (scene == null || scene.children.none { shouldTrack(entity, it) }) {
            existingRuntime?.remove(this)
            return null
        }

        val runtime = AttachmentRegistry.attachments(entity).runtime
        val track = runtime.getOrPut(this) {
            EntityColliderTrack(historyTicks, poseBeforeRead)
        }
        if (advance || track.history.isEmpty()) {
            track.advance(entity, advance || poseOnRead)
        }
        return track
    }
}
