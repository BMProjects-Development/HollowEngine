package ru.hollowhorizon.hollowengine.common.npcs.navigation

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import kotlinx.serialization.Serializable
import net.minecraft.tags.EntityTypeTags
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.Attributes
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.common.attachments.api.componentOrNull
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorDescription
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorRange
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.RequiresExtension
import ru.hollowhorizon.hollowengine.common.scene.RootOnly
import kotlin.math.floor
import kotlin.math.min
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

private const val LANG = Lang.Hollowengine.Component.Hollowengine.Entity.NAVIGATION

/**
 * How an engine NPC finds its way and what it may do on it. Lives on the server only: the client sees
 * the NPC move and needs nothing of this.
 */
@Registerable
@RootOnly
@RequiresExtension(Entity::class)
@SerialName("hollowengine:entity/navigation")
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.CURVE_ID)
@EditorDescription(Lang.Hollowengine.Component.Hollowengine.Entity.Navigation.HINT)
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.ENTITIES)
class NavigationComponent(
    var path: PathSettings = PathSettings(),
    var jumps: JumpSettings = JumpSettings(),
    var movement: MovementSettings = MovementSettings(),
    var avoid: AvoidSettings = AvoidSettings(),
    var flight: FlightSettings = FlightSettings(),
) : Component()

/** What the NPC keeps off on its way: water, and blocks it walks around or never steps on. */
@Serializable
@SchemaType
data class AvoidSettings(
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Entity.Navigation.Swim.HINT)
    val swim: Boolean = true,
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Entity.Navigation.WaterCost.HINT)
    @EditorRange(min = 0.0)
    val waterCost: Float = 8f,
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Entity.Navigation.Entities.HINT)
    val entities: Boolean = true,
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Entity.Navigation.Blocks.HINT)
    val blocks: List<BlockCost> = emptyList(),
)

/**
 * A block, or a block tag written `#namespace:path`, and what stepping onto or into one costs, in blocks of
 * walking; a negative cost is never.
 */
@Serializable
@SchemaType
data class BlockCost(
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Entity.Navigation.Block.HINT)
    val block: String = "",
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Entity.Navigation.Cost.HINT)
    val cost: Float = 8f,
)

/** How the NPC walks its path: how it speeds up and slows down, and which way it may walk. */
@Serializable
@SchemaType
data class MovementSettings(
    /** Seconds from standing to full speed. */
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Entity.Navigation.Acceleration.HINT)
    @EditorRange(0.0, 3.0)
    val acceleration: Float = 0.3f,
    /** Seconds from full speed to a stop, at the end of the path and before sharp turns. */
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Entity.Navigation.Deceleration.HINT)
    @EditorRange(0.0, 3.0)
    val deceleration: Float = 0.5f,
    /** How much faster it walks on a long straight stretch; 1 never speeds up. */
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Entity.Navigation.StraightBoost.HINT)
    @EditorRange(1.0, 2.0)
    val straightBoost: Float = 1.1f,
    /** How long, in blocks, a straight stretch ahead has to be for it to speed up. */
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Entity.Navigation.StraightLength.HINT)
    @EditorRange(min = 1.0)
    val straightLength: Float = 8f,
    /** The longest walk, in blocks, it takes backward to a point behind it rather than turning round; zero always turns. */
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Entity.Navigation.Backstep.HINT)
    @EditorRange(min = 0.0)
    val backstep: Float = 2f,
    /** Its speed walking backward, as a share of walking forward. */
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Entity.Navigation.BackwardSpeed.HINT)
    @EditorRange(0.1, 1.0, slider = true)
    val backwardSpeed: Float = 0.6f,
    /** Its speed walking sideways, as a share of walking forward. */
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Entity.Navigation.SidewaysSpeed.HINT)
    @EditorRange(0.1, 1.0, slider = true)
    val sidewaysSpeed: Float = 0.8f,
)

@Serializable
@SchemaType
data class PathSettings(
    /** Walks the found path in straight lines wherever nothing is in the way, instead of block by block. */
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Entity.Navigation.Straighten.HINT)
    val straighten: Boolean = true,
    /** Steps off ledges higher than a block instead of looking for a way down. */
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Entity.Navigation.DropDown.HINT)
    val dropDown: Boolean = true,
    /** The fall damage the NPC accepts for a shorter way down, in half-hearts; zero falls only as far as it is safe. */
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Entity.Navigation.FallDamage.HINT)
    @EditorRange(min = 0.0)
    val fallDamage: Float = 0f,
)

@Serializable
@SchemaType
data class JumpSettings(
    /** Jumps over gaps onto ground at the height it takes off from. */
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Entity.Navigation.JumpLevel.HINT)
    val jumpLevel: Boolean = true,
    /** Jumps over gaps onto ground a block higher. */
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Entity.Navigation.JumpUp.HINT)
    val jumpUp: Boolean = true,
    /** Jumps over gaps onto lower ground. */
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Entity.Navigation.JumpDown.HINT)
    val jumpDown: Boolean = true,
    /** The widest gap, in blocks, it tries to jump; the run-up decides whether it really can. */
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Entity.Navigation.MaxGap.HINT)
    @EditorRange(1.0, 4.0, slider = true)
    val maxGap: Int = 2,
    /** How many blocks of walking a jump is worth: it jumps when going around is longer by more than this. */
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Entity.Navigation.JumpCost.HINT)
    @EditorRange(min = 0.0)
    val jumpCost: Float = 3f,
    /** How much faster than its own speed it runs up to a jump over a gap. */
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Entity.Navigation.RunUp.HINT)
    @EditorRange(1.0, 3.0)
    val runUp: Float = 1.5f,
) {
    val jumpsGaps: Boolean get() = jumpLevel || jumpUp || jumpDown
}

/** The highest fall [mob] takes for a shorter way: as high as costs it no more than [PathSettings.fallDamage]. */
internal fun PathSettings.maxFall(mob: LivingEntity): Double {
    if (mob.type.`is`(EntityTypeTags.FALL_DAMAGE_IMMUNE)) return MAX_FALL
    val multiplier = mob.getAttributeValue(Attributes.FALL_DAMAGE_MULTIPLIER)
    if (multiplier <= 0.0) return MAX_FALL
    val tolerated = floor(fallDamage.toDouble()) / multiplier
    return min(mob.getAttributeValue(Attributes.SAFE_FALL_DISTANCE) + tolerated, MAX_FALL)
}

/** How many blocks [mob] steps down off a ledge. */
internal fun PathSettings.maxDrop(mob: LivingEntity): Int = if (dropDown) floor(maxFall(mob)).toInt() else 1

/** The most a fall is ever planned for, damage or not. */
private const val MAX_FALL = 64.0

/** The navigation component of this entity, read without creating any attachments for it. */
val Entity.navigationComponent: NavigationComponent?
    get() = componentOrNull()
