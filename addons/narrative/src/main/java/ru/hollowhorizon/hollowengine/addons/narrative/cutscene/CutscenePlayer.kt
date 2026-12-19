package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import net.minecraft.client.Minecraft
import net.minecraft.world.level.Level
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

/** Local game presentation. The legacy camera source is only acquired for camera documents. */
@ClientOnly
object CutscenePlayer {
    private class Showing(val level: Level, val run: CutsceneRun, val view: CutsceneView) {
        var frame: HollowUiFrame? = null
        val renderer = lazy { MinecraftUiRenderer() }

        fun release(reason: CutsceneResult) {
            try {
                run.finish(reason)
            } finally {
                if (renderer.isInitialized()) renderer.value.close()
            }
        }
    }

    private var showing: Showing? = null
    val current get() = showing?.run

    fun play(path: String, loop: Boolean, anchor: CutsceneAnchor) {
        val level = Minecraft.getInstance().level ?: return
        when (val asset = CutsceneStorage.load(path)) {
            is CutsceneData -> {
                release(CutsceneResult.REPLACED)
                CutsceneCameraSystem.play(asset, loop, anchor)
            }
            is CutsceneAsset -> {
                val ref = asset.placement.reference
                val location = if (ref != null) CutsceneLandmarks.capture(level, ref.uuid)
                    else CutsceneLocation(level.dimension().location().toString(), emptyMap())
                val run = CutsceneRun(path, asset, loop, anchor, location = location)
                try {
                    val next = Showing(level, run, run.openView(gameHud = true))
                    release(CutsceneResult.REPLACED)
                    CutsceneCameraSystem.stop()
                    WorldSceneBinding.of(run.root.scene).attach(WorldViews.game(level))
                    showing = next
                } catch (failure: Exception) {
                    run.finish(CutsceneResult.FAILED)
                    throw failure
                }
            }
        }
    }

    fun stop() {
        release(CutsceneResult.CANCELLED)
        CutsceneCameraSystem.stop()
    }

    private fun release(reason: CutsceneResult) {
        val active = showing ?: return
        showing = null
        active.release(reason)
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
        if (event.level.isClientSide && event.level === showing?.level) release(CutsceneResult.CANCELLED)
    }

    @SubscribeEvent
    fun onTick(event: RenderTickEvent.Pre) = present { active ->
        val client = event.minecraft
        if (client.level !== active.level || client.player == null) {
            release(CutsceneResult.CANCELLED)
            return@present
        }
        if (!client.isPaused) active.run.advance(client.timer.realtimeDeltaTicks / 20f)
        active.run.result?.let {
            release(it)
            return@present
        }
        val window = client.window
        val width = window.guiScaledWidth.toFloat()
        val height = window.guiScaledHeight.toFloat()
        active.frame = if (width > 0f && height > 0f) active.view.frame(width, height, System.nanoTime()).also {
            it.prepareCameraImages(window.guiScale.toFloat())
            it.requestPlayerInputs()
        } else null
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
