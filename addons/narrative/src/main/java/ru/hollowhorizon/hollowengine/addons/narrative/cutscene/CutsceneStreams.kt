package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import kotlinx.serialization.Serializable
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.player.Player
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.entity.player.PlayerEvent
import ru.hollowhorizon.hollowengine.common.events.level.LevelEvent
import ru.hollowhorizon.hollowengine.common.events.server.ServerEvent
import ru.hollowhorizon.hollowengine.common.events.tick.TickEvent
import ru.hollowhorizon.hollowengine.common.network.HollowAddonPacket
import ru.hollowhorizon.hollowengine.common.network.HollowPacketHandler
import ru.hollowhorizon.hollowengine.common.network.trackCameraChunks
import ru.hollowhorizon.hollowengine.common.utils.isPhysicalClient
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import java.io.FileNotFoundException
import java.util.UUID

@Serializable
data class CutsceneStream(
    @Serializable(with = ForUuid::class) val id: UUID,
    val dimension: String,
    val basis: CutsceneBasis,
)

/** A distant entity can be outside the viewer's entity tracking range even while its chunks are visible. */
@Serializable
@HollowPacketHandler(HollowPacketHandler.Direction.TO_CLIENT)
internal class CutsceneAnchorPacket(
    @Serializable(with = ForUuid::class) val id: UUID,
    val basis: CutsceneBasis,
) : HollowAddonPacket {
    override fun handle(player: Player) {
        if (isPhysicalClient && player.level().isClientSide) CutscenePlayer.anchorUpdate(id, basis)
    }
}

/** The client can report a playhead or release its own session. It never supplies a file, pose or chunk. */
@Serializable
@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
internal class CutsceneProgressPacket(
    @Serializable(with = ForUuid::class) val id: UUID,
    val seconds: Float?,
) : HollowAddonPacket {
    override fun handle(player: Player) {
        if (player is ServerPlayer) CutsceneStreams.progress(player, id, seconds)
    }
}

/** Owned by the server thread. A replacement gets a fresh ID even when replaying the same file. */
internal object CutsceneStreams {
    private const val REPORT_TIMEOUT_TICKS = 20 * 15
    private const val UPDATE_TICKS = 4
    private val sessions = mutableMapOf<UUID, Session>()

    private class Session(
        val player: ServerPlayer, val stream: CutsceneStream, asset: CutsceneAsset, loop: Boolean,
        val anchor: CutsceneAnchor,
    ) : AutoCloseable {
        val level = player.serverLevel()
        val duration = asset.duration
        val plan = CutsceneChunkPlan(asset, stream.basis, loop,
            asset.resolveCast(level, asset.participants.mapNotNull { level.getEntity(it.uuid) }))
        var lastReport = level.server.tickCount
        var lastUpdate = lastReport - UPDATE_TICKS
        var pending: Float? = null
        private var placement = stream.basis
        private val authored = asset.placement.offset

        fun update(seconds: Float) {
            if (CutsceneAnchors.follows(anchor)) {
                val next = CutsceneAnchors.place(authored, anchor, CutsceneAnchors.target(anchor, player))
                if (next != placement && anchor.kind == CutsceneAnchorKind.ENTITY)
                    CutsceneAnchorPacket(stream.id, next).send(player)
                placement = next
            }
            player.trackCameraChunks(stream.id, plan.centers(seconds, placement))
        }

        override fun close() {
            try {
                if (level === player.level() && !player.hasDisconnected()) player.trackCameraChunks(stream.id, emptyList())
            } finally {
                plan.close()
            }
        }
    }

    fun start(player: ServerPlayer, path: String, loop: Boolean, anchor: CutsceneAnchor) {
        val level = player.serverLevel()
        check(level.server.isSameThread)
        if (player.hasDisconnected()) return
        val asset = try {
            CutsceneStorage.load(path)
        } catch (_: FileNotFoundException) {
            // A client-only asset may still use the player's existing chunks.
            null
        }
        val next = asset?.let {
            val location = CutsceneLandmarks.capture(level, asset.placement.reference?.uuid)
            val authored = asset.placement.resolve(location)
            val basis = requireNotNull(authored.basis) { "Cannot place $path: ${authored.problem}" }
            val binding = if (asset.placement.reference == null) anchor else CutsceneAnchor.WHERE_RECORDED
            val placement = CutsceneAnchors.place(basis, binding, CutsceneAnchors.target(binding, player))
            val session = Session(player, CutsceneStream(UUID.randomUUID(), location.dimension, placement), asset, loop, binding)
            if (session.plan.hasCameras) session else {
                session.close()
                null
            }
        }
        try {
            PlayCutscenePacket(path, loop, anchor, next?.stream).send(player)
        } catch (failure: Exception) {
            next?.close()
            throw failure
        }
        // The client releases the previous ID only after preparing its replacement.
        if (next != null) sessions[next.stream.id] = next
    }

    fun progress(player: ServerPlayer, id: UUID, seconds: Float?) {
        val session = sessions[id] ?: return
        if (player !== session.player || player.level() !== session.level) return
        if (seconds == null) {
            sessions.remove(id)?.close()
            return
        }
        if (seconds !in 0f..session.duration) return
        session.lastReport = session.level.server.tickCount
        session.pending = seconds
    }

    @SubscribeEvent
    fun tick(event: TickEvent.Server) {
        if (sessions.isEmpty()) return
        val now = event.server.tickCount
        val iterator = sessions.values.iterator()
        while (iterator.hasNext()) {
            val session = iterator.next()
            val player = session.player
            if (session.level.server !== event.server) continue
            if (player.level() !== session.level || player.hasDisconnected() || !player.isAlive ||
                now - session.lastReport > REPORT_TIMEOUT_TICKS) {
                iterator.remove()
                session.close()
                continue
            }
            val seconds = session.pending ?: continue
            if (now - session.lastUpdate < UPDATE_TICKS) continue
            session.pending = null
            session.lastUpdate = now
            try {
                session.update(seconds)
            } catch (failure: Exception) {
                iterator.remove()
                session.close()
                HollowEngine.LOGGER.error("Failed to stream cutscene cameras for {}", player.uuid, failure)
            }
        }
    }

    fun stop(player: ServerPlayer) {
        sessions.values.filter { it.player === player }.forEach { sessions.remove(it.stream.id)?.close() }
    }

    @SubscribeEvent
    fun leave(event: PlayerEvent.Leave) {
        (event.player as? ServerPlayer)?.let(::stop)
    }

    @SubscribeEvent
    fun unload(event: LevelEvent.Unload) {
        if (event.level.isClientSide) return
        sessions.values.filter { it.level === event.level }.forEach { stop(it.player) }
    }

    @SubscribeEvent
    fun shutdown(event: ServerEvent.Stoping) = close(event.server)

    fun close(server: MinecraftServer) {
        sessions.values.filter { it.level.server === server }.forEach { stop(it.player) }
    }
}
