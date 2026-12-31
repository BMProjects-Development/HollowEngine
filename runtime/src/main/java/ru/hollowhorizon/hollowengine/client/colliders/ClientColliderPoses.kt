package ru.hollowhorizon.hollowengine.client.colliders

import net.minecraft.client.Minecraft
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneOrNull
import ru.hollowhorizon.hollowengine.common.colliders.*

/**
 * The colliders of an entity on this client: on the pose the renderer last gave its scene hierarchy
 * (across all mounted models, nested models, and standalone [ru.hollowhorizon.hollowengine.common.scene.SceneObject]s),
 * so they are where the player sees them.
 */
object ClientColliderPoses {
    fun of(entity: Entity): List<EntityCollider> {
        val scene = entity.sceneOrNull ?: return emptyList()
        val partialTick = Minecraft.getInstance().timer.getGameTimeDeltaPartialTick(false)
        val host = hostLinearMatrix(entity, partialTick)
        val origin = hostPosition(entity, partialTick)
        val placed = scene.children.flatMap { it.placeSceneColliders(host, origin) }
        if (placed.isEmpty()) return emptyList()
        return applyOverrides(entity, placed)
    }

    /**
     * Where the name over [entity] hangs relative to its feet: above the top of its colliders as drawn, where
     * vanilla puts it above the top of its box, so it follows the model as it stands, crouches or lies.
     */
    fun nameplateAttachment(entity: Entity, vanilla: Vec3): Vec3 {
        val colliders = of(entity)
        if (colliders.isEmpty()) return vanilla
        val partialTick = Minecraft.getInstance().timer.getGameTimeDeltaPartialTick(false)
        val top = colliders.maxOf { it.volume.bounds.maxY } - hostPosition(entity, partialTick).y - 0.2
        return Vec3(vanilla.x, top, vanilla.z)
    }

    /** All collider specs across [entity]'s models and standalone scene objects. */
    fun specs(entity: Entity): List<Pair<String?, Collider>> =
        entity.sceneOrNull?.children?.flatMap { it.collectSceneColliderSpecs() }.orEmpty()
}
