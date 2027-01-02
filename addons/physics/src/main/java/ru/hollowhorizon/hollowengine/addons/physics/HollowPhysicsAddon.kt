package ru.hollowhorizon.hollowengine.addons.physics

import kotlinx.coroutines.CoroutineScope
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.addons.physics.collider.HullFitter
import ru.hollowhorizon.hollowengine.addons.physics.collider.JoltColliderFactory
import ru.hollowhorizon.hollowengine.addons.physics.collider.JoltColliderShapes
import ru.hollowhorizon.hollowengine.addons.physics.collider.PhysicsColliderShapes
import ru.hollowhorizon.hollowengine.addons.physics.collider.ProceduralPhysicsColliderFitter
import ru.hollowhorizon.hollowengine.addons.physics.generated.Assets
import ru.hollowhorizon.hollowengine.addons.physics.generated.Lang
import ru.hollowhorizon.hollowengine.addons.physics.ragdoll.RagdollReplicas
import ru.hollowhorizon.hollowengine.addons.physics.ragdoll.RagdollState
import ru.hollowhorizon.hollowengine.addons.physics.ragdoll.RagdollStateSpec
import ru.hollowhorizon.hollowengine.addons.physics.rig.*
import ru.hollowhorizon.hollowengine.addons.physics.world.PhysicsWorlds
import ru.hollowhorizon.hollowengine.api.extensions.closeWith
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorStateFactories
import ru.hollowhorizon.hollowengine.client.models.internal.rig.ColliderFitters
import ru.hollowhorizon.hollowengine.client.models.internal.rig.RigOverlays
import ru.hollowhorizon.hollowengine.client.models.internal.rig.RigPreviews
import ru.hollowhorizon.hollowengine.client.models.internal.rig.SceneGenerators
import ru.hollowhorizon.hollowengine.common.addons.HollowAddonContext
import ru.hollowhorizon.hollowengine.common.addons.HollowAddonEntrypoint
import ru.hollowhorizon.hollowengine.common.colliders.ColliderShapeFactories
import ru.hollowhorizon.hollowengine.common.colliders.ColliderShapeTypes
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.level.LevelEvent
import ru.hollowhorizon.hollowengine.common.events.tick.TickEvent
import ru.hollowhorizon.hollowengine.common.models.AnimatorStateTypes

/**
 * Physics for HollowEngine, on Jolt.
 */
class HollowPhysicsAddon : HollowAddonEntrypoint {
    override suspend fun load(context: HollowAddonContext, scope: CoroutineScope) {
        AnimatorStateTypes.register(RagdollStateSpec.TYPE).closeWith(scope)
        AnimatorStateFactories.register(RagdollStateSpec.TYPE_ID) { spec ->
            RagdollState(spec as RagdollStateSpec)
        }.closeWith(scope)

        PhysicsColliderShapes.TYPES.forEach { type ->
            ColliderShapeTypes.register(type).closeWith(scope)
            ColliderShapeFactories.register(type.id, JoltColliderFactory).closeWith(scope)
        }

        RigPreviews.register("hollowengine:physics/ragdoll") { RagdollPreview() }.closeWith(scope)
        RigOverlays.register(PhysicsRigOverlay.ID, PhysicsRigOverlay).closeWith(scope)
        SceneGenerators.register(
            id = RagdollSceneGenerator.ID,
            titleKey = Lang.Hollowengine.Gui.RigEditor.GENERATE_RAGDOLL,
            generator = RagdollSceneGenerator,
            icon = Assets.HollowenginePhysics.Textures.Gui.Icons.RAGDOLL_ID,
        ).closeWith(scope)
        ColliderFitters.register(HullFitter.ID, HullFitter).closeWith(scope)
        ColliderFitters.registerProcedural(ProceduralPhysicsColliderFitter.ID, ProceduralPhysicsColliderFitter).closeWith(scope)

        if (JoltNatives.ensureLoaded().isSuccess) {
            HollowEngine.LOGGER.info("Physics is ready")
        }
    }

    override suspend fun unload(context: HollowAddonContext) {
        PhysicsWorlds.closeAll()
        JoltColliderShapes.clear()
    }

    /**
     * The client keeps the simulation of the level it is in, and the ragdolls the server sent of entities it still has.
     */
    @ClientOnly
    @SubscribeEvent
    fun onClientTick(event: TickEvent.Client) {
        val level = event.minecraft.level
        PhysicsWorlds.retainClient(level)
        level?.let { PhysicsWorlds.find(it)?.tick(SECONDS_PER_TICK) }
        if (level == null) RagdollReplicas.clear() else RagdollReplicas.retain { level.getEntity(it) != null }
    }

    /** The server ticks the simulation of each of its levels; the ragdolls in it are stepped as they are posed. */
    @SubscribeEvent
    fun onServerTick(event: TickEvent.Server) {
        PhysicsWorlds.serverWorlds.forEach { it.tick(SECONDS_PER_TICK) }
    }

    @SubscribeEvent
    fun onLevelUnload(event: LevelEvent.Unload) {
        if (!event.level.isClientSide) PhysicsWorlds.close(event.level)
    }

    private companion object {
        const val SECONDS_PER_TICK = 1f / 20f
    }
}
