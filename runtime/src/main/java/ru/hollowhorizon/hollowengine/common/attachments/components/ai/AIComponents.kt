package ru.hollowhorizon.hollowengine.common.attachments.components.ai

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import kotlinx.serialization.Serializable
import net.minecraft.core.registries.Registries
import net.minecraft.resources.ResourceKey
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.RequiresExtension
import ru.hollowhorizon.hollowengine.common.scene.FormerlyOnRoot
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForResourceLocation
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForVec3
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.*

private val EMPTY_UUID: UUID = UUID(0L, 0L)

@Serializable
@SchemaType
data class EntityReference(

    val uuid: @Serializable(ForUuid::class) UUID = EMPTY_UUID,

    val level: @Serializable(ForResourceLocation::class) ResourceLocation = "minecraft:overworld".rl,
) {
    fun isEmpty(): Boolean = uuid == EMPTY_UUID

    fun resolve(origin: Level): Entity? {
        if (isEmpty()) return null
        val targetLevel: ServerLevel = if (origin.dimension().location() == level) {
            origin as? ServerLevel ?: return null
        } else {
            origin.server?.getLevel(ResourceKey.create(Registries.DIMENSION, level)) ?: return null
        }
        return targetLevel.getEntity(uuid)
    }
}

@Serializable
enum class LookTargetMode {
    ENTITY,
    POSITION,
}

@Registerable
@FormerlyOnRoot
@RequiresExtension(Scene::class, Entity::class)
@SerialName("hollowengine:look_at_target")
@EditorCategory("hollowengine.gui.component_categories.behavior")
@EditorIcon("hollowengine:textures/gui/icons/eye.svg")
class LookAtTargetComponent(

    var enabled: Boolean = true,

    var targetMode: LookTargetMode = LookTargetMode.ENTITY,

    var targetEntity: EntityReference = EntityReference(),

    var targetPosition: Vec3 = Vec3.ZERO,

    var yawSpeed: Float = 10f,

    var pitchSpeed: Float = 10f,
) : Component()

@Registerable
@FormerlyOnRoot
@RequiresExtension(Scene::class, Entity::class)
@SerialName("hollowengine:follow_target")
@EditorCategory("hollowengine.gui.component_categories.behavior")
@EditorIcon("hollowengine:textures/gui/icons/players.svg")
class FollowTargetComponent(

    var enabled: Boolean = true,

    var targetEntity: EntityReference = EntityReference(),

    var speed: Float = 1f,

    var preferredDistance: Float = 2f,

    var maxDistance: Float = 24f,
) : Component()

@Registerable
@FormerlyOnRoot
@RequiresExtension(Scene::class, Entity::class)
@SerialName("hollowengine:move_to_position")
@EditorCategory("hollowengine.gui.component_categories.behavior")
@EditorIcon("hollowengine:textures/gui/icons/gizmo_translate.svg")
class MoveToPositionComponent(

    var enabled: Boolean = true,

    var target: Vec3 = Vec3.ZERO,

    var speed: Float = 1f,

    var arrivalRadius: Float = 1.5f,

    var stopOnArrival: Boolean = true,
) : Component()

@Registerable
@FormerlyOnRoot
@RequiresExtension(Scene::class, Entity::class)
@SerialName("hollowengine:attack_target")
@EditorCategory("hollowengine.gui.component_categories.behavior")
@EditorIcon("hollowengine:textures/gui/icons/interaction.svg")
class AttackTargetComponent(

    var enabled: Boolean = true,

    var targetEntity: EntityReference = EntityReference(),

    var attackRange: Float = 2f,

    var chaseRange: Float = 16f,

    var forgetDistance: Float = 32f,

    var cooldownTicks: Int = 20,
) : Component()

@Registerable
@FormerlyOnRoot
@RequiresExtension(Scene::class, Entity::class)
@SerialName("hollowengine:pickup_loot")
@EditorCategory("hollowengine.gui.component_categories.behavior")
@EditorIcon("hollowengine:textures/gui/icons/box.svg")
class PickupLootComponent(

    var enabled: Boolean = true,

    var radius: Float = 6f,

    var scanIntervalTicks: Int = 10,
) : Component()

@Serializable
@SchemaType
data class PatrolPoint(

    val position: @Serializable(ForVec3::class) Vec3 = Vec3.ZERO,

    val waitTicks: Int = 0,

    val lookAtNextPoint: Boolean = true,
)

@Registerable
@FormerlyOnRoot
@RequiresExtension(Scene::class, Entity::class)
@SerialName("hollowengine:patrol_path")
@EditorCategory("hollowengine.gui.component_categories.behavior")
@EditorIcon("hollowengine:textures/gui/icons/curve.svg")
class PatrolPathComponent(

    var enabled: Boolean = true,

    var points: List<PatrolPoint> = emptyList(),

    var loop: Boolean = true,

    var speed: Float = 1f,

    var arrivalRadius: Float = 1.5f,
) : Component()
