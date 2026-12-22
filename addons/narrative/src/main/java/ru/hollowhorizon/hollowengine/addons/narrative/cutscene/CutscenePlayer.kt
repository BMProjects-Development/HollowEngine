package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.common.attachments.sync.EntityStateSync
import ru.hollowhorizon.hollowengine.common.events.entity.EntityLoadedEvent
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
        val clock = if (stream?.physical == true) CutsceneClock() else null
        private var changed = false
        private val listeners = if (clock == null) emptyList() else listOf(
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
                    chunks?.release(notifyServer)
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
        val asset = CutsceneStorage.load(path)
        val ref = asset.placement.reference
        val location = if (ref != null && stream == null) CutsceneLandmarks.capture(level, ref.uuid)
            else CutsceneLocation(level.dimension().location().toString(), emptyMap())
        val physical = stream?.physical == true
        require(physical == asset.participants.isNotEmpty()) { "Participant playback requires a matching server run" }
        val actors = asset.resolveCast(level, level.entitiesForRendering(), partial = physical)
        val run = CutsceneRun(path, asset, loop, anchor, location = location, serverPlacement = stream?.basis,
            actors = actors, deferred = true, serverDriven = physical)
        try {
            run.validateReplacement(current)
            val view = run.openView(gameHud = true)
            WorldSceneBinding.of(run.root.scene).attach(WorldViews.game(level))
            release(CutsceneResult.REPLACED)
            run.activate()
            showing = Showing(level, run, view, stream?.let { CutsceneChunkWatch(level, it) }, stream)
        } catch (failure: Exception) {
            run.finish(CutsceneResult.FAILED)
            throw failure
        }
    }

    internal fun anchorUpdate(id: UUID, basis: CutsceneBasis) {
        showing?.takeIf { it.stream?.id == id }?.fallback = basis
    }

    internal fun clock(id: UUID, ticks: Long, result: CutsceneResult?) = present { active ->
        if (active.stream?.id != id) return@present
        val clock = active.clock ?: return@present
        clock.report(ticks)
        if (result != null) {
            if (result == CutsceneResult.COMPLETED) {
                active.updateCast()
                val remaining = active.run.asset.duration - active.run.seconds
                active.run.advance(if (active.run.asset.animation.hasRules) clock.advance(0f) else remaining)
            }
            if (showing === active) release(result, notifyServer = false)
        }
    }

    fun stop() {
        release(CutsceneResult.CANCELLED)
    }

    internal fun unload() {
        release(CutsceneResult.CANCELLED, notifyServer = false)
    }

    private fun release(reason: CutsceneResult, notifyServer: Boolean = true) {
        val active = showing ?: return
        showing = null
        active.release(reason, notifyServer)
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
        active.frame = frame?.takeIf { active.chunks?.prepare(active.run, it, now) != false }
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
