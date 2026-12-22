package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.common.attachments.sync.EntityStateSync
import ru.hollowhorizon.hollowengine.common.events.entity.EntityLoadedEvent
import ru.hollowhorizon.hollowengine.common.events.entity.player.PlayerEvent
import ru.hollowhorizon.hollowengine.common.events.entity.EntityEvent
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.render.WorldSceneBinding
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.client.ui.HollowUiFrame
import ru.hollowhorizon.hollowengine.client.ui.render.MinecraftUiRenderer
import ru.hollowhorizon.hollowengine.client.ui.scene.CameraPresentation
import ru.hollowhorizon.hollowengine.client.ui.scene.cameraPresentation
import ru.hollowhorizon.hollowengine.client.ui.scene.prepareCameraImages
import ru.hollowhorizon.hollowengine.client.ui.scene.requestPlayerInputs
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.PlayerViewEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderHudEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderTickEvent
import ru.hollowhorizon.hollowengine.common.events.level.LevelEvent
import java.util.UUID

/** Local presentation of a scene and its camera outputs. */
@ClientOnly
object CutscenePlayer {
    private class Showing(
        val level: ClientLevel, val run: CutsceneRun, val view: CutsceneView, val chunks: CutsceneChunkWatch?,
        val stream: CutsceneStream?,
    ) {
        var fallback = stream?.basis
        var frame: HollowUiFrame? = null
        val renderer = lazy { MinecraftUiRenderer() }
        val clock = if (stream?.shared == true) CutsceneClock() else null
        var generation = -1L
        private var changed = false
        private val listeners = if (run.asset.participants.isEmpty()) emptyList() else listOf(
            EntityLoadedEvent.register { invalidate(it.entity) },
            EntityEvent.ClientRemoved.register { invalidate(it.entity) },
            EntityStateSync.watchScenes(::invalidate),
        )

        private fun invalidate(entity: Entity) {
            if (entity.level() === level && run.asset.participants.any { it.uuid == entity.uuid }) changed = true
        }

        fun updateCast() {
            if (!changed) return
            changed = false
            run.rebind(run.asset.resolveCast(level, level.entitiesForRendering(), partial = true))
        }

        fun release(reason: CutsceneResult, notifyServer: Boolean) {
            listeners.forEach { it.close() }
            try {
                run.finish(reason)
            } finally {
                try {
                    chunks?.release(notifyServer, reason)
                } finally {
                    if (renderer.isInitialized()) renderer.value.close()
                }
            }
        }
    }

    private var showing: Showing? = null
    val current get() = showing?.run

    fun play(path: String, loop: Boolean, anchor: CutsceneAnchor, stream: CutsceneStream? = null) {
        val level = Minecraft.getInstance().level ?: return
        require(stream == null || stream.dimension == level.dimension().location().toString())
        val asset = if (stream == null) CutsceneStorage.load(path) else CutsceneStorage.resource(path, stream.revision).asset
        val ref = asset.placement.reference
        val location = if (ref != null && stream == null) CutsceneLandmarks.capture(level, ref.uuid)
            else CutsceneLocation(level.dimension().location().toString(), emptyMap())
        val physical = asset.participants.isNotEmpty()
        require(!physical || stream != null) { "Participant playback requires a matching server run" }
        val actors = asset.resolveCast(level, level.entitiesForRendering(), partial = physical)
        val run = CutsceneRun(path, asset, loop, anchor, location = location, serverPlacement = stream?.basis,
            actors = actors, deferred = true, serverDriven = stream?.shared == true, partialCast = physical)
        try {
            run.validateReplacement(current)
            val view = run.openView(gameHud = true)
            WorldSceneBinding.of(run.root.scene).attach(WorldViews.game(level))
            val old = showing
            val next = Showing(level, run, view, stream?.let { CutsceneChunkWatch(level, it) }, stream)
            try {
                if (stream?.shared == true) {
                    Minecraft.getInstance().gameMode?.stopDestroyBlock()
                    Minecraft.getInstance().player?.stopUsingItem()
                }
                run.activate(old?.run, stream?.seconds ?: 0f)
            } catch (failure: Exception) {
                runCatching { next.release(CutsceneResult.FAILED, false) }.exceptionOrNull()?.let(failure::addSuppressed)
                throw failure
            }
            showing = next
            if (old != null) dispose(old, CutsceneResult.REPLACED, true)
        } catch (failure: Exception) {
            run.finish(CutsceneResult.FAILED)
            throw failure
        }
    }

    internal fun anchorUpdate(id: UUID, basis: CutsceneBasis) {
        showing?.takeIf { it.stream?.id == id }?.fallback = basis
    }

    internal fun clock(id: UUID, ticks: Long, seconds: Float, generation: Long) = present { active ->
        if (active.stream?.id != id || generation < active.generation) return@present
        if (active.generation != generation) {
            active.generation = generation
            active.chunks?.generation = generation
            active.clock?.align(ticks)
            active.updateCast()
            active.run.seek(seconds)
        } else active.clock?.report(ticks)
    }

    internal fun stop(id: UUID, reason: CutsceneResult) {
        if (showing?.stream?.id == id) release(reason, notifyServer = false)
    }

    internal val shared get() = showing?.stream?.shared == true

    fun stop() {
        if (!shared) release(CutsceneResult.CANCELLED)
    }

    internal fun unload() {
        release(CutsceneResult.CANCELLED, notifyServer = false)
    }

    private fun release(reason: CutsceneResult, notifyServer: Boolean = true) {
        val active = showing ?: return
        showing = null
        dispose(active, reason, notifyServer)
    }

    private fun dispose(active: Showing, reason: CutsceneResult, notifyServer: Boolean) {
        try {
            active.release(reason, notifyServer)
        } catch (failure: Exception) {
            HollowEngine.LOGGER.error("Failed to release presentation {}", active.run.path, failure)
        }
    }

    private inline fun present(block: (Showing) -> Unit) {
        val active = showing ?: return
        active.run.result?.let { return release(it) }
        try {
            block(active)
        } catch (failure: Exception) {
            HollowEngine.LOGGER.error("Failed to present cutscene {}", active.run.path, failure)
            release(CutsceneResult.FAILED)
        }
    }

    @SubscribeEvent
    fun gameplay(event: PlayerEvent.GameplayInput) {
        if (event.player.level().isClientSide && shared) event.isCanceled = true
    }

    @SubscribeEvent
    fun onUnload(event: LevelEvent.Unload) {
        if (event.level.isClientSide && event.level === showing?.level) release(CutsceneResult.CANCELLED, notifyServer = false)
    }

    @SubscribeEvent
    fun onTick(event: RenderTickEvent.Pre) = present { active ->
        val client = event.minecraft
        val player = client.player
        if (client.level !== active.level || player == null || (active.chunks != null && !player.isAlive)) {
            release(CutsceneResult.CANCELLED)
            return@present
        }
        active.updateCast()
        if (active.run.follows) active.run.follow(CutsceneAnchors.target(active.run.anchor, player) ?: active.fallback)
        if (!client.isPaused && active.chunks?.waiting != true) {
            val delta = client.timer.realtimeDeltaTicks
            active.run.advance(active.clock?.advance(delta) ?: (delta / ServerCutsceneRun.TICKS_PER_SECOND))
        }
        active.run.result?.let {
            release(it)
            return@present
        }
        val window = client.window
        val width = window.guiScaledWidth.toFloat()
        val height = window.guiScaledHeight.toFloat()
        val now = System.nanoTime()
        val frame = if (width > 0f && height > 0f) active.view.frame(width, height, now) else null
        active.frame = frame?.takeIf {
            active.chunks?.prepare(active.run, it, now) != false && (active.clock == null || active.generation >= 0)
        }
        active.frame?.let {
            it.prepareCameraImages(window.width, window.height)
            it.requestPlayerInputs()
        }
    }

    @SubscribeEvent
    fun onPlayerView(event: PlayerViewEvent) = present { active ->
        val frame = active.frame ?: return@present
        if (active.run.asset.playerBackground) {
            event.requirePlayerView()
            return@present
        }
        when (frame.cameraPresentation()) {
            CameraPresentation.READY -> event.replacePlayerView()
            CameraPresentation.UNAVAILABLE -> {
                active.frame = null
                event.requirePlayerView()
            }
            CameraPresentation.NONE -> Unit
        }
    }

    // RenderHudEvent runs after HUD projections. Story fades use the default priority.
    @SubscribeEvent(priority = 1)
    fun onHud(event: RenderHudEvent) = present { active ->
        val frame = active.frame ?: return@present
        event.guiGraphics.flush()
        active.renderer.value.render(frame)
    }
}
