package ru.hollowhorizon.hollowengine.client.handlers

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import net.minecraft.client.Minecraft
import ru.hollowhorizon.hollowengine.bridge.ScenePlayerPosition
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderTickEvent
import ru.hollowhorizon.hollowengine.common.events.tick.TickEvent
import ru.hollowhorizon.hollowengine.common.utils.isLogicalClient

object TickHandler {
    var serverTick = 0
        private set

    val currentFrame get() = if (isLogicalClient) clientFrame else serverTick
    val partialTick
        get() = Minecraft.getInstance()?.timer?.getGameTimeDeltaPartialTick(false) ?: 0f

    val deltaFrameTime
        get() = (Minecraft.getInstance()?.timer?.realtimeDeltaTicks ?: 0f) / 20f
    val gameTime get() = currentFrame + partialTick

    private val renderEpoch = System.nanoTime()
    internal var frameNanos = renderEpoch
        private set

    /** Monotonic session time for material passes, including paused frames. */
    internal var renderSeconds = 0f
        private set

    var renderFrame: Long = 0L
        private set

    var clientFrame: Int = 0
        internal set(value) {
            field = value
            _frameFlow.update { value }
        }
    private val _frameFlow = MutableStateFlow(0)
    val frameFlow: StateFlow<Int> = _frameFlow.asStateFlow()

    @SubscribeEvent
    @ClientOnly
    fun onRenderFrame(event: RenderTickEvent.Pre) {
        frameNanos = System.nanoTime()
        renderSeconds = ((frameNanos - renderEpoch) * 1e-9).toFloat()
        renderFrame++
    }

    @SubscribeEvent
    @ClientOnly
    fun onClientTick(event: TickEvent.Client) {
        event.minecraft.player?.let { player ->
            (player.connection as ScenePlayerPosition.Receiver).`hollowengine$applyPosition`(player)
        }
        clientFrame++
    }

    @SubscribeEvent
    fun onServerTick(event: TickEvent.Server) {
        serverTick++
    }
}
