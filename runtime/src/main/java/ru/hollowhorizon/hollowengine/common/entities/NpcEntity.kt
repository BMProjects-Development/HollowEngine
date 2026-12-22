package ru.hollowhorizon.hollowengine.common.entities

import com.mojang.authlib.GameProfile
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.syncher.EntityDataSerializers
import net.minecraft.network.syncher.SynchedEntityData
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.PathfinderMob
import net.minecraft.world.entity.ai.attributes.AttributeSupplier
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.ai.goal.FloatGoal
import net.minecraft.world.entity.ai.goal.GoalSelector
import net.minecraft.world.entity.ai.goal.MeleeAttackGoal
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.GameType
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.common.animation.AnimationPlayback
import ru.hollowhorizon.hollowengine.common.scene.hasStagedMotion
import ru.hollowhorizon.hollowengine.common.coroutines.coroutineScope
import ru.hollowhorizon.hollowengine.common.npcs.actions.NpcActionController
import ru.hollowhorizon.hollowengine.common.npcs.inventory.NpcInventory
import ru.hollowhorizon.hollowengine.common.npcs.navigation.NpcMoveControl
import ru.hollowhorizon.hollowengine.common.npcs.navigation.NpcPathNavigation
import ru.hollowhorizon.hollowengine.common.npcs.navigation.maxDrop
import ru.hollowhorizon.hollowengine.common.registry.ModEntities
import ru.hollowhorizon.hollowengine.common.utils.FakePlayer
import ru.hollowhorizon.hollowengine.common.utils.mutableAttributes
import java.util.*

class NpcEntity : PathfinderMob {
    constructor(level: Level) : super(ModEntities.NPC_ENTITY, level)
    constructor(type: EntityType<NpcEntity>, world: Level) : super(type, world)

    init {
        moveControl = NpcMoveControl(this)
    }

    private var sceneTurnTick = -1

    override fun defineSynchedData(builder: SynchedEntityData.Builder) {
        super.defineSynchedData(builder)
        builder.define(SCENE_TURN, false)
    }

    /** Vanilla synchronizes body yaw through yRot and head yaw separately. */
    internal fun applySceneTurn(yaw: Float) {
        yRot = yaw
        yBodyRot = yaw
        sceneTurnTick = tickCount
        entityData.set(SCENE_TURN, true)
    }

    val sceneTurn: Float? get() = yRot.takeIf { entityData.get(SCENE_TURN) }

    /** A cut can arrive before vanilla sends the new body rotation mode. */
    fun applyPlacementCut(x: Double, y: Double, z: Double, turn: Float?) {
        check(level().isClientSide)
        lerpTo(x, y, z, turn ?: yRot, xRot, 0)
        setPos(x, y, z)
        if (turn != null) {
            applySceneTurn(turn)
            yBodyRotO = turn
        } else entityData.set(SCENE_TURN, false)
        setOldPosAndRot()
    }

    override fun tickHeadTurn(bodyRotation: Float, distance: Float): Float {
        if (entityData.get(SCENE_TURN)) {
            if (level().isClientSide || tickCount - sceneTurnTick <= 1) {
                yBodyRot = yRot
                return distance
            }
            entityData.set(SCENE_TURN, false)
        }
        return super.tickHeadTurn(bodyRotation, distance)
    }

    val goals: GoalSelector get() = goalSelector

    private val actionController = lazy { NpcActionController(coroutineScope, ::interruptActions) }
    val actions by actionController
    val isControlled: Boolean get() = actionController.isInitialized() && actions.isControlled

    private fun interruptActions() {
        goalSelector.availableGoals.filter { it.isRunning }.forEach { it.stop() }
        targetSelector.availableGoals.filter { it.isRunning }.forEach { it.stop() }
        npcNavigation.interrupt()
        AnimationPlayback.interrupt(this)
    }

    override fun isEffectiveAi(): Boolean = super.isEffectiveAi() && !isControlled

    val inventory = NpcInventory()

    private var cachedFakePlayer: ServerPlayer? = null

    val fakePlayer: ServerPlayer
        get() {
            val level = level() as ServerLevel
            return cachedFakePlayer?.takeIf { it.level() === level } ?: FakePlayer.create(
                level,
                GameProfile(fakePlayerUuid(), "npc_${uuid.toString().take(12)}"),
            ).also { player ->
                player.setGameMode(GameType.SURVIVAL)
                cachedFakePlayer = player
            }
        }

    var maxDeathTime: Int = 20

    /**
     * Keeps the chunks around the NPC loaded and ticking wherever it goes, across server restarts. Loading costs
     * the server like a player standing there; turn it off once the NPC no longer needs it.
     */
    var isForceLoaded: Boolean = false

    /** Keeps the NPC's record after it dies, so a script can still find it; otherwise death removes it for good. */
    var keepAfterDeath: Boolean = false

    /** How many `forceLoad { }` blocks are running for this NPC. */
    internal var forceLoadCalls: Int = 0

    /** Whether the chunks around the NPC are held loaded right now. */
    val keepsChunksLoaded: Boolean get() = isForceLoaded || forceLoadCalls > 0

    /**
     * The vehicle the NPC rode when it was saved. Vehicles leave NPCs out of their own NBT, so the NPC keeps the
     * link and takes its seat again once both are back in the level.
     */
    internal var savedVehicle: UUID? = null

    private fun fakePlayerUuid(): UUID = UUID.nameUUIDFromBytes("hollowengine:npc:$uuid".encodeToByteArray())

    init {
        setCanPickUpLoot(true)
    }


    override fun createNavigation(pLevel: Level) = NpcPathNavigation(pLevel, this)

    val npcNavigation: NpcPathNavigation get() = navigation as NpcPathNavigation

    /** How far it steps off a ledge, by its navigation settings rather than by its health as mobs do. */
    override fun getMaxFallDistance(): Int = npcNavigation.settings.path.maxDrop(this)

    override fun registerGoals() {
        goalSelector.addGoal(1, FloatGoal(this))
        goalSelector.addGoal(1, MeleeAttackGoal(this, 1.0, false))
    }

    override fun shouldDespawnInPeaceful() = false
    override fun canPickUpLoot() = true
    override fun wantsToPickUp(pStack: ItemStack) = false

    override fun travel(input: Vec3) {
        if (hasStagedMotion) deltaMovement = Vec3.ZERO else super.travel(input)
    }

    override fun aiStep() {
        updateSwingTime()
        super.aiStep()
    }

    override fun removeWhenFarAway(dist: Double) = false
    override fun isPersistenceRequired() = true

    override fun addAdditionalSaveData(compound: CompoundTag) {
        super.addAdditionalSaveData(compound)
        compound.put(INVENTORY_KEY, CompoundTag().also { inventory.save(it, registryAccess()) })
        if (npcNavigation.pilot.isAirborne) compound.putBoolean(FLYING_KEY, true)
        if (isForceLoaded) compound.putBoolean(FORCE_LOADED_KEY, true)
        if (keepAfterDeath) compound.putBoolean(KEEP_AFTER_DEATH_KEY, true)
        (vehicle?.uuid ?: savedVehicle)?.let { compound.putUUID(VEHICLE_KEY, it) }
    }

    override fun readAdditionalSaveData(compound: CompoundTag) {
        super.readAdditionalSaveData(compound)
        if (compound.contains(INVENTORY_KEY)) {
            inventory.load(compound.getCompound(INVENTORY_KEY), registryAccess())
        }
        npcNavigation.pilot.restore(compound.getBoolean(FLYING_KEY))
        isForceLoaded = compound.getBoolean(FORCE_LOADED_KEY)
        keepAfterDeath = compound.getBoolean(KEEP_AFTER_DEATH_KEY)
        savedVehicle = if (compound.hasUUID(VEHICLE_KEY)) compound.getUUID(VEHICLE_KEY) else null
    }

    override fun tickDeath() {
        ++this.deathTime

        val c0 = this.deathTime >= this.maxDeathTime
        val c1 = !this.level().isClientSide()
        val c2 = !this.isRemoved
        if (c0 && c1 && c2) {
            this.level().broadcastEntityEvent(this, 60)
            this.remove(RemovalReason.KILLED)
        }
    }

    val pickupDistance get() = pickupReach

    fun seat() {
        SeatEntity.seat(this)
    }

    fun standup() {
        vehicle?.let { stopRiding() }
    }

    fun clearTarget() {
        target = null
    }

    fun setAttributes(attributes: Map<String, Float>) {
        attributes.forEach { (attributeName, value) ->
            if (!value.isFinite()) return@forEach
            val location = ResourceLocation.tryParse(attributeName) ?: return@forEach
            val attribute = BuiltInRegistries.ATTRIBUTE.getHolder(location).orElse(null) ?: return@forEach
            this.attributes.mutableAttributes.getOrCreate(attribute).baseValue = attribute.value().sanitizeValue(value.toDouble())
        }
    }


    companion object {
        private val SCENE_TURN = SynchedEntityData.defineId(NpcEntity::class.java, EntityDataSerializers.BOOLEAN)
        private const val INVENTORY_KEY = "NpcInventory"
        private const val FLYING_KEY = "NpcFlying"
        private const val FORCE_LOADED_KEY = "NpcForceLoaded"
        private const val KEEP_AFTER_DEATH_KEY = "NpcKeepAfterDeath"
        private const val VEHICLE_KEY = "NpcVehicle"

        fun createAttributes(): AttributeSupplier.Builder {
            return createLivingAttributes()
                .add(Attributes.MAX_HEALTH, 20.0)
                .add(Attributes.MOVEMENT_SPEED, 0.23)
                .add(Attributes.ARMOR, 0.0)
                .add(Attributes.ARMOR_TOUGHNESS, 0.0)
                .add(Attributes.ATTACK_DAMAGE, 1.0)
                .add(Attributes.ATTACK_SPEED, 4.0)
                .add(Attributes.ATTACK_KNOCKBACK, 0.0)
                .add(Attributes.FOLLOW_RANGE, 128.0)
                .add(Attributes.KNOCKBACK_RESISTANCE, 0.0)
                .add(Attributes.FLYING_SPEED, 0.4)
                .add(Attributes.LUCK, 0.0)
        }

    }
}
