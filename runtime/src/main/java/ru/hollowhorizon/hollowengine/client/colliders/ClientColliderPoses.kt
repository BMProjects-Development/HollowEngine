package ru.hollowhorizon.hollowengine.client.colliders

import net.minecraft.client.Minecraft
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.client.models.internal.manager.RigAssets
import ru.hollowhorizon.hollowengine.client.models.internal.v2.ModelAttachment
import ru.hollowhorizon.hollowengine.client.models.internal.v2.modelInstanceOrNull
import ru.hollowhorizon.hollowengine.client.models.internal.v2.rigComponentId
import ru.hollowhorizon.hollowengine.client.scene.modelAttachmentOf
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.binding.ModelNodeEntry
import ru.hollowhorizon.hollowengine.common.attachments.binding.modelNodes
import ru.hollowhorizon.hollowengine.common.colliders.*
import ru.hollowhorizon.hollowengine.common.models.ModelAttachmentSpec
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.models.ModelRig
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f

/**
 * The colliders of an entity on this client: on the pose the renderer last gave its model and the models
 * hung on it, so they are where the player sees them. A model that was never drawn has none to offer.
 */
object ClientColliderPoses {
    private val rigs = EntityRigs { model -> RigAssets.of(ResourceLocation.tryParse(model)) }

    fun of(entity: Entity): List<EntityCollider> {
        val node = modelNode(entity) ?: return emptyList()
        if (rig(entity)?.hasColliders() != true) return emptyList()

        val instance = entity.modelInstanceOrNull(node) ?: return emptyList()
        val partialTick = Minecraft.getInstance().timer.getGameTimeDeltaPartialTick(false)
        val host = hostLinearMatrix(entity, partialTick)
        val root = instance.attachment.globalMatrix
        val visited = setOfNotNull(node.model.model.takeIf(String::isNotBlank))
        val placed = DrawnScope(instance.attachment, root, visited).placeColliders(
            host,
            hostPosition(entity, partialTick),
        )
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

    /** The rig of [entity]'s model with what it hangs on it, the colliders of nested models gathered in. */
    fun rig(entity: Entity): ModelRig? = modelNode(entity)?.let { rigs.of(entity, it) }

    private fun modelNode(entity: Entity): ModelNodeEntry? =
        entity.modelNodes().firstOrNull()

    /** A drawn model as its colliders see it, the models drawn on it included. */
    private class DrawnScope(private val model: ModelAttachment, override val modelMatrix: Mat4f?, visited: Set<String>) : ColliderScope {
        override val poseNodes: Collection<SceneObject> get() = model.scenePoseNodes.values
        override val rig: ModelRig get() = model.rig

        override val nested: List<ColliderScope> = model.rig.allAttachments().mapNotNull { (bone, spec) ->
            if (spec !is ModelAttachmentSpec) return@mapNotNull null
            if (spec.model.isNotBlank() && spec.model in visited) return@mapNotNull null
            val nextVisited = if (spec.model.isBlank()) visited else visited + spec.model
            val holder = if (bone == null) model.sceneRoot else model.findNode(bone)?.sceneObject ?: return@mapNotNull null
            val drawn = holder.modelAttachmentOf(rigComponentId(spec.id)) ?: return@mapNotNull null
            DrawnScope(drawn, drawn.globalMatrix, nextVisited)
        }
    }
}
