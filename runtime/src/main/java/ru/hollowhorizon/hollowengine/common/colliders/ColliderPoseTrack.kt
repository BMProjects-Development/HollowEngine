package ru.hollowhorizon.hollowengine.common.colliders

import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.AABB
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.scene.SceneObject

/**
 * Tick-by-tick collider history for one entity read directly from its live [SceneObject] hierarchy.
 */
internal class EntityColliderTrack(
    private val historyTicks: Int,
    private val poseBeforeRead: (Entity, SceneObject) -> Unit,
) : AutoCloseable {
    private var posedAt = Long.MIN_VALUE

    val history = ArrayDeque<List<EntityCollider>>()

    /** Everything the colliders cover this tick, or null when the entity has none. */
    var bounds: AABB? = null
        private set

    fun advance(entity: Entity) {
        val now = entity.level().gameTime
        if (posedAt == now && history.isNotEmpty()) return
        posedAt = now

        val root = entity.sceneObjectOrNull ?: return
        poseBeforeRead(entity, root)
        val combined = root.placeSceneColliders(hostLinearMatrix(entity, 1f), hostPosition(entity, 1f))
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
    private val poseBeforeRead: (Entity, SceneObject) -> Unit,
) {
    /**
     * The track of [entity], or null when nothing in its scene needs posing or collision history.
     * Only the tick poses it again with [advance]: callers asking mid-tick see the last recorded poses.
     */
    fun track(entity: Entity, advance: Boolean = false): EntityColliderTrack? {
        val root = entity.sceneObjectOrNull
        val existingRuntime = AttachmentRegistry.attachmentsOrNull(entity)?.runtime
        if (root == null || !shouldTrack(entity, root)) {
            existingRuntime?.remove(this)
            return null
        }

        val runtime = AttachmentRegistry.attachments(entity).runtime
        val track = runtime.getOrPut(this) {
            EntityColliderTrack(historyTicks, poseBeforeRead)
        }
        if (advance || track.history.isEmpty()) {
            track.advance(entity)
        }
        return track
    }
}
