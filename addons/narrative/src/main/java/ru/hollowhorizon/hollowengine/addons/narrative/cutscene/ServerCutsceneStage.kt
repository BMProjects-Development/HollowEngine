package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import ru.hollowhorizon.hollowengine.common.animation.AnimationTransition
import kotlinx.serialization.Serializable
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.player.Player
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AuthoredAnimationClip
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.network.HollowAddonPacket
import ru.hollowhorizon.hollowengine.common.network.HollowPacketHandler
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.SceneAnimationSample
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeScriptRuntime
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.common.utils.isPhysicalClient
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import java.util.UUID

/** The stage is sampled at the authoritative playhead only. Camera lookahead has its own data scene. */
internal class ServerCutsceneStage(
    asset: CutsceneAsset,
    animation: AnimationAsset,
    level: ServerLevel,
    handle: CutsceneHandle,
    placement: () -> CutsceneBasis,
    actor: (UUID) -> SceneObject?,
) : AutoCloseable {
    private var ready = false
    private val scene = Scene(object : SceneContext by SceneContext.SERVER {
        override val scriptHostReady get() = ready
        override fun worldSpace() = placement().space
        override fun resolveExternalScene(ownerId: UUID) = actor(ownerId)
        override fun resolveExternalOwner(ownerId: UUID) = actor(ownerId)?.scene
    })
    private val root = scene.create("cutscene")
    private val clip = AuthoredAnimationClip(animation.previewTarget, animation)
    val transition = AnimationTransition()
    val sync = SceneScriptSync(scene)

    init {
        try {
            scene.setExtension(level.server)
            scene.setExtension(level)
            scene.setExtension(handle)
            asset.scene.applyTo(root)
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    fun sample(seconds: Float) {
        SceneAnimationSample(root, clip, seconds, transition = transition).evaluate()
        if (!ready) {
            ready = true
            NodeScriptRuntime.activatePending(scene)
        }
    }

    fun dispatch(player: ServerPlayer, request: SceneUiRequest) {
        val node = scene.resolve(request.projectionNode) ?: return
        val projection = node.component(request.projectionId) as? ScreenProjection ?: return
        if (!projection.interactive || !projection.isActive || node.hasEnabledComponent<UiMarker>()) return
        if (generateSequence(node.parent) { it.parent }.any { it.componentOfType<UiSurface>(true) != null }) return
        val surface = projection.resolveSurface() ?: return
        if (surface.scene !== scene || !surface.isActive) return
        request.dispatch(player, projection, surface)
    }

    override fun close() {
        transition.clear()
        sync.close()
        scene.close()
    }
}

@Serializable
@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
internal class CutsceneActionPacket(
    @Serializable(with = ForUuid::class) val session: UUID,
    val generation: Long,
    val request: SceneUiRequest,
) : HollowAddonPacket {
    override fun handle(player: Player) {
        if (player is ServerPlayer) CutsceneStreams.action(player, session, generation, request)
    }
}

@Serializable
@HollowPacketHandler(HollowPacketHandler.Direction.TO_CLIENT)
internal class CutsceneScriptsPacket(
    @Serializable(with = ForUuid::class) val session: UUID,
    val update: SceneScriptUpdate,
) : HollowAddonPacket {
    override fun handle(player: Player) {
        if (isPhysicalClient && player.level().isClientSide) CutscenePlayer.scripts(session, update)
    }
}
