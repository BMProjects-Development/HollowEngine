package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import ru.hollowhorizon.hollowengine.common.animation.AnimationBlend
import ru.hollowhorizon.hollowengine.common.utils.math.Easing
import ru.hollowhorizon.hollowengine.common.utils.math.Easing.Easing as Curve
import kotlinx.serialization.Serializable
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.player.Player
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.entity.player.PlayerEvent
import ru.hollowhorizon.hollowengine.common.events.level.LevelEvent
import ru.hollowhorizon.hollowengine.common.events.level.WorldSoundEvent
import ru.hollowhorizon.hollowengine.common.events.server.ServerEvent
import ru.hollowhorizon.hollowengine.common.events.tick.TickEvent
import ru.hollowhorizon.hollowengine.common.network.HollowAddonPacket
import ru.hollowhorizon.hollowengine.common.network.HollowPacketHandler
import ru.hollowhorizon.hollowengine.common.network.trackCameraChunks
import ru.hollowhorizon.hollowengine.common.ui.scene.SceneUiRequest
import ru.hollowhorizon.hollowengine.common.ui.scene.SceneScriptUpdate
import ru.hollowhorizon.hollowengine.common.utils.isPhysicalClient
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import java.util.UUID

@Serializable
data class CutsceneStream(
    @Serializable(with = ForUuid::class) val id: UUID,
    val dimension: String,
    val basis: CutsceneBasis,
    val shared: Boolean,
    val revision: String,
    val seconds: Float,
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

/** A run owns the simulation. A viewer owns only the delivery of one presentation. */
internal object CutsceneStreams {
    private const val REPORT_TIMEOUT_TICKS = 20 * 15
    private const val PREPARE_TICKS = 20 * 10
    internal const val UPDATE_TICKS = 4
    private val sessions = linkedMapOf<UUID, Session>()
    private val runs = linkedMapOf<UUID, Show>()

    private class Show(
        val level: ServerLevel, val resource: CutsceneResource, val handle: CutsceneHandle,
        val run: ServerCutsceneRun, val loop: Boolean, val anchor: CutsceneAnchor,
        var placement: CutsceneBasis, val stopWhenEmpty: Boolean,
    ) {
        val audience = linkedSetOf<Session>()
        val created = level.server.tickCount
        val id get() = handle.id
        val asset get() = resource.asset
        private val events = asset.animation.events.sortedBy { it.time }
        var localTime = 0f
        var localGeneration = 0L
        var localBlend: AnimationBlend? = null
        val transition get() = if (handle.shared) run.transition else localBlend
        var entered = false
        var closing = false
        val seconds get() = if (handle.shared) run.seconds else localTime
        val generation get() = if (handle.shared) run.generation else localGeneration

        fun localProgress(time: Float) {
            val before = localTime
            val first = !entered
            localBlend?.let {
                it.advance(if (loop && before > time) asset.duration - before + time else (time - before).coerceAtLeast(0f))
                if (it.finished) localBlend = null
            }
            val version = localGeneration
            entered = true
            localTime = time
            fun emit(from: Float, to: Float, includeStart: Boolean) {
                for (event in events) {
                    if (closing || version != localGeneration) return
                    if ((event.time > from || includeStart && event.time == from) && event.time <= to) handle.emit(event)
                }
            }
            if (loop && before > time) {
                emit(before, asset.duration, false)
                emit(0f, time, true)
            } else emit(before, time, first)
        }
    }

    private class Session(
        val player: ServerPlayer, val stream: CutsceneStream, val show: Show, val initial: Boolean,
    ) {
        var ready = false
        var accepted = false
        var lastReport = show.level.server.tickCount
        var lastUpdate = lastReport - UPDATE_TICKS
        var generation = -1L
        private var clockStarted = false
        private var scriptsSent = false
        val id get() = stream.id
        val connected get() = show.level === player.level() && !player.hasDisconnected()

        fun update(now: Int, changes: SceneScriptUpdate?) {
            if (!accepted) return
            val sync = show.run.stage?.sync
            if (sync != null && (!scriptsSent || changes != null)) {
                val update = if (scriptsSent || changes?.subscriptions != null) checkNotNull(changes) else sync.snapshot()
                CutsceneScriptsPacket(id, update).send(player)
                scriptsSent = true
            }
            val changed = generation != show.generation
            val blend = if (changed && (clockStarted || !show.handle.shared)) show.transition else null
            val starting = show.handle.shared && show.run.started && !clockStarted
            if (!changed && !starting && now - lastUpdate < UPDATE_TICKS) return
            lastUpdate = now
            generation = show.generation
            val plan = show.run.plan
            if (plan.hasCameras) player.trackCameraChunks(id, plan.centers(show.seconds, show.placement))
            if ((show.handle.shared && show.run.started) || (!show.handle.shared && changed && generation > 0)) {
                CutsceneClockPacket(id, show.run.ticks, show.seconds, generation, blend?.let(::CutsceneBlend)).send(player)
                clockStarted = true
            }
        }
    }

    fun current(player: ServerPlayer) = sessions.values.lastOrNull { it.player === player }?.show?.handle
    fun viewers(id: UUID) = runs[id]?.audience?.map { it.player }.orEmpty()
    fun active(level: ServerLevel) = runs.values.filter { it.level === level }.map { it.handle }
    fun controls(player: ServerPlayer) = sessions.values.any { it.player === player && it.accepted && it.show.handle.shared }

    fun start(
        level: ServerLevel, path: String, players: Collection<ServerPlayer>, loop: Boolean, anchor: CutsceneAnchor,
        shared: Boolean = false, stopWhenEmpty: Boolean = loop,
    ): CutsceneHandle {
        check(level.server.isSameThread)
        val audience = players.distinct()
        require(audience.all { it.level() === level && it.isAlive && !it.hasDisconnected() }) { "Invalid audience" }
        val resource = CutsceneStorage.resource(path, LogicalSide.SERVER)
        val asset = resource.asset
        val location = CutsceneLandmarks.capture(level, asset.placement.reference)
        val authored = asset.placement.resolve(location)
        val basis = requireNotNull(authored.basis) { "Cannot place $path: ${authored.problem}" }
        val binding = when {
            asset.placement.reference != null -> CutsceneAnchor.WHERE_RECORDED
            anchor.kind == CutsceneAnchorKind.PLAYER -> {
                val player = requireNotNull(audience.singleOrNull()) { "A player-relative show requires one origin" }
                anchor.copy(kind = CutsceneAnchorKind.ENTITY, entityUuid = player.uuid.toString(), entityId = player.id)
            }
            asset.participants.any { it.uuid.toString() == anchor.entityUuid } -> anchor.copy(follow = false)
            else -> anchor
        }
        val placement = CutsceneAnchors.place(basis, binding, CutsceneAnchors.target(binding, level))
        val run = ServerCutsceneRun(asset, placement, loop, { asset.serverCast(level) },
            { it.isEmbodied(level) }, { scene, save -> scene.publishPlacement(level, save) })
        val handle = CutsceneHandle(run.id, resource.location.toString(), shared || run.plan.needsServerStage || run.controlledIds.isNotEmpty() || audience.size != 1)
        val show = Show(level, resource, handle, run, loop, binding, placement,
            stopWhenEmpty || !shared && run.plan.needsServerStage)
        try {
            for (other in runs.values) {
                if (other.level !== level || other.closing || other.run.result != null) continue
                require(run.controlledIds.none { it in other.run.controlledIds }) { "Cutscene participant is already in use" }
            }
            run.validate(null)
            run.onMarker = handle::emit
            run.onPlacementCut = ::sendPlacementCut
            runs[run.id] = show
            for (player in audience) attach(show, player, initial = true)
            return handle
        } catch (failure: Exception) {
            close(show, CutsceneResult.FAILED)
            throw failure
        }
    }

    private fun attach(show: Show, player: ServerPlayer, initial: Boolean) {
        val stream = CutsceneStream(UUID.randomUUID(), show.level.dimension().location().toString(),
            show.placement, show.handle.shared, show.resource.revision, show.seconds)
        val session = Session(player, stream, show, initial)
        PlayCutscenePacket(show.handle.path, show.loop, show.anchor, stream).send(player)
        sessions[session.id] = session
        show.audience += session
    }

    fun join(id: UUID, player: ServerPlayer): Boolean {
        val show = runs[id] ?: return false
        if (!show.handle.shared || show.closing || show.level !== player.level() || !player.isAlive ||
            player.hasDisconnected() || show.audience.any { it.player === player }) return false
        attach(show, player, initial = false)
        return true
    }

    /** Relinquish only the sessions created by the caller, even if a viewer left and rejoined. */
    fun releaseInitialAudience(id: UUID) {
        val show = runs[id] ?: return
        check(show.level.server.isSameThread)
        if (show.audience.all { it.initial }) {
            close(show, CutsceneResult.CANCELLED)
        } else {
            for (session in show.audience.filter { it.initial }) detach(session, CutsceneResult.CANCELLED)
        }
    }

    fun leave(id: UUID, player: ServerPlayer): Boolean {
        val session = runs[id]?.audience?.firstOrNull { it.player === player } ?: return false
        detach(session, CutsceneResult.CANCELLED)
        return true
    }

    fun action(player: ServerPlayer, id: UUID, generation: Long, request: SceneUiRequest) {
        val session = sessions[id] ?: return
        val show = session.show
        if (session.player !== player || !session.ready || !session.connected || !player.isAlive || player.isSpectator) return
        if (show.closing || generation != show.generation || generation != session.generation) return
        try {
            show.run.stage?.dispatch(player, request)
        } catch (failure: Exception) {
            fail(show, failure)
        }
    }

    fun progress(player: ServerPlayer, id: UUID, seconds: Float?, ready: Boolean, result: CutsceneResult?, generation: Long) {
        val session = sessions[id] ?: return
        if (player !== session.player || !session.connected) return
        val show = session.show
        try {
            if (seconds == null) {
                if (!show.handle.shared && result == CutsceneResult.COMPLETED) show.localProgress(show.asset.duration)
                detach(session, result ?: CutsceneResult.CANCELLED, notify = false)
                return
            }
            if (seconds !in 0f..show.asset.duration) return
            session.lastReport = show.level.server.tickCount
            if (!session.accepted && show.handle.shared) player.stopUsingItem()
            session.accepted = true
            if (ready) session.ready = true
            if (!show.handle.shared && ready && generation == show.generation) show.localProgress(seconds)
        } catch (failure: Exception) {
            fail(show, failure)
        }
    }

    @SubscribeEvent
    fun gameplay(event: PlayerEvent.GameplayInput) {
        val player = event.player as? ServerPlayer ?: return
        if (controls(player)) event.isCanceled = true
    }

    @SubscribeEvent
    fun worldSound(event: WorldSoundEvent) {
        val radius = event.range * event.range
        for (session in sessions.values) {
            val player = session.player
            if (!session.accepted || !session.connected || event.excluded === player ||
                player.level().dimension() != event.dimension || player.distanceToSqr(event.position) < radius) continue
            if (session.show.run.plan.listeners.any { it.distanceToSqr(event.position) < radius })
                player.connection.send(event.packet)
        }
    }

    @SubscribeEvent(priority = 1)
    fun tick(event: TickEvent.Server) {
        val now = event.server.tickCount
        for (show in runs.values.toList()) {
            if (show.level.server !== event.server || show.closing) continue
            try {
                for (session in show.audience.toList()) {
                    if (!session.connected || !session.player.isAlive || now - session.lastReport > REPORT_TIMEOUT_TICKS)
                        detach(session, CutsceneResult.CANCELLED)
                }
                if (show.closing) continue
                if (show.handle.shared) {
                    val run = show.run
                    val ready = show.audience.all { it.ready } ||
                        now - show.created >= PREPARE_TICKS && show.audience.any { it.accepted }
                    if (run.started || ready) {
                        if (!run.started && run.plan.needsServerStage) {
                            run.startStage(show.level, show.handle) { show.placement }
                        }
                        run.tick()
                        if (show.closing) continue
                        if (run.result != null) {
                            close(show, checkNotNull(run.result))
                            continue
                        }
                    }
                }
                updateAnchor(show)
                val changes = show.run.stage?.sync?.drain()
                for (session in show.audience.toList()) {
                    try {
                        session.update(now, changes)
                    } catch (failure: Exception) {
                        HollowEngine.LOGGER.error("Failed to update cutscene viewer {}", session.player.uuid, failure)
                        detach(session, CutsceneResult.FAILED)
                    }
                }
            } catch (failure: Exception) {
                fail(show, failure)
            }
        }
    }

    private fun updateAnchor(show: Show) {
        if (!CutsceneAnchors.follows(show.anchor)) return
        val target = CutsceneAnchors.target(show.anchor, show.level) ?: return
        val next = CutsceneAnchors.place(show.asset.placement.offset, show.anchor, target)
        if (next == show.placement) return
        show.placement = next
        for (session in show.audience) CutsceneAnchorPacket(session.id, next).send(session.player)
    }

    fun jump(id: UUID, name: String, blend: Float, easing: Curve): Boolean {
        val marker = runs[id]?.asset?.animation?.events?.firstOrNull { it.name == name } ?: return false
        return seek(id, marker.time, blend, easing)
    }

    fun seek(id: UUID, seconds: Float, blend: Float, easing: Curve): Boolean {
        val show = runs[id] ?: return false
        if (show.closing || seconds !in 0f..show.asset.duration) return false
        check(show.level.server.isSameThread)
        if (blend > 0f) Easing.id(easing)
        if (show.handle.shared) show.run.seek(seconds, blend, easing) else {
            show.localBlend = AnimationBlend.forSeek(blend, easing, show.asset.duration - seconds, show.loop)
            show.run.plan.beginTransition(show.localTime, show.localBlend)
            show.localGeneration++
            show.localTime = seconds
            show.entered = true
        }
        return true
    }

    fun end(id: UUID, skip: Boolean): Boolean {
        val show = runs[id] ?: return false
        if (show.closing || skip && show.audience.size > 1) return false
        if (skip && show.handle.shared) {
            try {
                show.run.skip()
            } catch (failure: Exception) {
                fail(show, failure)
                return false
            }
        }
        close(show, if (skip) CutsceneResult.COMPLETED else CutsceneResult.CANCELLED)
        return true
    }

    fun endShow(player: ServerPlayer, skip: Boolean): Boolean {
        val handle = current(player) ?: return false
        return if (skip) handle.skip() else handle.removeViewer(player)
    }

    private fun detach(session: Session, reason: CutsceneResult, notify: Boolean = true) {
        if (sessions.remove(session.id) == null) return
        val show = session.show
        show.audience.remove(session)
        if (session.connected) {
            safely { session.player.trackCameraChunks(session.id, emptyList()) }
            if (notify) safely { StopCutscenePacket(session.id, reason).send(session.player) }
        }
        if (!show.closing && show.audience.isEmpty() && (!show.run.started || show.stopWhenEmpty)) close(show, reason)
    }

    private fun fail(show: Show, failure: Exception) {
        HollowEngine.LOGGER.error("Failed to play cutscene {}", show.handle.path, failure)
        close(show, CutsceneResult.FAILED)
    }

    private inline fun safely(block: () -> Unit): Boolean = try {
        block()
        true
    } catch (failure: Exception) {
        HollowEngine.LOGGER.error("Failed to release cutscene resources", failure)
        false
    }

    private fun close(show: Show, reason: CutsceneResult) {
        if (show.closing) return
        show.closing = true
        runs.remove(show.id)
        val result = if (safely { show.run.finish(reason) }) reason else CutsceneResult.FAILED
        for (session in show.audience.toList()) detach(session, result)
        show.handle.complete(result)
    }

    @SubscribeEvent
    fun leave(event: PlayerEvent.Leave) {
        sessions.values.filter { it.player === event.player }.forEach { detach(it, CutsceneResult.CANCELLED, notify = false) }
    }

    @SubscribeEvent
    fun unload(event: LevelEvent.Unload) {
        if (!event.level.isClientSide)
            runs.values.filter { it.level === event.level }.forEach { close(it, CutsceneResult.CANCELLED) }
    }

    @SubscribeEvent
    fun shutdown(event: ServerEvent.Stoping) = close(event.server)

    fun close(server: MinecraftServer) {
        runs.values.filter { it.level.server === server }.forEach { close(it, CutsceneResult.CANCELLED) }
    }
}

/** The client can report a playhead or release its own session. It never supplies a file, pose or chunk. */
@Serializable
@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
internal class CutsceneProgressPacket(
    @Serializable(with = ForUuid::class) val id: UUID,
    val seconds: Float?,
    val ready: Boolean = false,
    val result: CutsceneResult? = null,
    val generation: Long = 0,
) : HollowAddonPacket {
    override fun handle(player: Player) {
        if (player is ServerPlayer) CutsceneStreams.progress(player, id, seconds, ready, result, generation)
    }
}

@Serializable
internal data class CutsceneBlend(val duration: Float, val easing: String, val elapsed: Float) {
    constructor(clock: AnimationBlend) : this(clock.duration, Easing.id(clock.easing), clock.elapsed)
    fun clock() = AnimationBlend(duration, Easing.resolve(easing), elapsed)
}

@Serializable
@HollowPacketHandler(HollowPacketHandler.Direction.TO_CLIENT)
internal class CutsceneClockPacket(
    @Serializable(with = ForUuid::class) val id: UUID,
    val ticks: Long, val seconds: Float, val generation: Long,
    val blend: CutsceneBlend? = null,
) : HollowAddonPacket {
    override fun handle(player: Player) {
        if (isPhysicalClient && player.level().isClientSide) CutscenePlayer.clock(id, ticks, seconds, generation, blend)
    }
}
