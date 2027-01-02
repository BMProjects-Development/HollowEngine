package ru.hollowhorizon.hollowengine.addons.mcp.client

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.minecraft.client.Minecraft
import org.lwjgl.glfw.GLFW.glfwGetFramebufferSize
import ru.hollowhorizon.hollowengine.addons.mcp.generated.Lang
import ru.hollowhorizon.hollowengine.client.camera.CameraDirector
import ru.hollowhorizon.hollowengine.client.camera.CameraPose
import ru.hollowhorizon.hollowengine.client.ui.screen.HollowWaitScreen
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.PlayerViewEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderItemInHandEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderTickEvent
import kotlin.time.Duration.Companion.seconds

internal enum class CaptureSource {
    WINDOW, GAME, WORLD;

    fun read(minecraft: Minecraft, region: PixelRegion? = null): FramePixels {
        if (this == WINDOW) {
            val width = IntArray(1)
            val height = IntArray(1)
            glfwGetFramebufferSize(minecraft.window.window, width, height)
            return FramePixels.read(0, width[0], height[0], region)
        }
        val target = minecraft.mainRenderTarget
        return FramePixels.read(target.frameBufferId, target.viewWidth, target.viewHeight, region)
    }
}

/**
 * Takes one frame out of the game's own render loop. A frame of the whole screen is read once it is
 * finished; a frame of the world alone is read after the level is drawn and before the GUI is.
 */
@ClientOnly
object FrameCapture {
    private class Request(val source: CaptureSource, val region: PixelRegion?, val waitForSections: Boolean) {
        val worldOnly get() = source == CaptureSource.WORLD
        val image = CompletableDeferred<FramePixels>()
        var frames = 0
        var settledFrames = 0
        val startedAt = System.currentTimeMillis()
    }

    private val requests = Mutex()

    /** The capture being waited for. Touched only on the render thread. */
    private var pending: Request? = null

    /**
     * Captures the next suitable frame; [pose] moves the camera there first and requires a world capture.
     * Null when no frame was drawn in time, as happens while the window is minimized.
     */
    internal suspend fun capture(source: CaptureSource, pose: CameraPose?, region: PixelRegion?): FramePixels? {
        return withTimeoutOrNull(CAPTURE_TIMEOUT) {
            requests.withLock { captureFrame(Minecraft.getInstance(), source, pose, region) }
        }
    }

    private suspend fun captureFrame(
        minecraft: Minecraft, source: CaptureSource, pose: CameraPose?, region: PixelRegion?,
    ): FramePixels {
        return withContext(minecraft.asCoroutineDispatcher()) {
            if (source == CaptureSource.WORLD && minecraft.level == null) error("No world is open, so there is nothing to capture but the menu")
            val request = Request(source, region, waitForSections = pose != null)
            val previousScreen = minecraft.screen
            val waitScreen = pose?.let {
                HollowWaitScreen(WAIT_HEADING.lang, WAIT_MESSAGE.lang).also(minecraft::setScreen)
            }
            val previousPose = CameraDirector.heldPose
            if (pose != null) CameraDirector.heldPose = pose
            pending = request
            try {
                request.image.await()
            } finally {
                pending = null
                if (pose != null && CameraDirector.heldPose === pose) CameraDirector.heldPose = previousPose
                if (waitScreen != null && minecraft.screen === waitScreen) minecraft.setScreen(previousScreen)
            }
        }
    }

    @SubscribeEvent
    fun onPlayerView(event: PlayerViewEvent) {
        if (pending?.worldOnly == true) event.requirePlayerView()
    }

    @SubscribeEvent
    fun onLevelRendered(event: RenderTickEvent.LevelRendered) {
        val request = pending?.takeIf { it.worldOnly } ?: return
        request.frames++
        if (request.waitForSections && !sectionsSettled(event.minecraft, request)) return
        complete(request, event.minecraft)
    }

    /** A picture of the world alone leaves out the hand too, which is drawn with the level. */
    @SubscribeEvent
    fun onRenderHand(event: RenderItemInHandEvent) {
        if (pending?.worldOnly == true) event.isCanceled = true
    }

    @SubscribeEvent(priority = Int.MIN_VALUE)
    fun onBlit(event: RenderTickEvent.Blit) {
        val request = pending?.takeIf { !it.worldOnly } ?: return
        complete(request, event.minecraft)
    }

    private fun sectionsSettled(minecraft: Minecraft, request: Request): Boolean {
        if (System.currentTimeMillis() - request.startedAt >= SETTLE_LIMIT_MILLIS) return true
        request.settledFrames = if (minecraft.levelRenderer.hasRenderedAllSections()) request.settledFrames + 1 else 0
        return request.frames >= MIN_SETTLE_FRAMES && request.settledFrames >= 2
    }

    private fun complete(request: Request, minecraft: Minecraft) {
        if (request.image.isCompleted) return
        try {
            request.image.complete(request.source.read(minecraft, request.region))
        } catch (failure: Exception) {
            request.image.completeExceptionally(failure)
        }
    }

    private const val WAIT_HEADING = Lang.HollowengineMcp.Wait.HEADING
    private const val WAIT_MESSAGE = Lang.HollowengineMcp.Wait.MESSAGE
    private const val MIN_SETTLE_FRAMES = 8
    private const val SETTLE_LIMIT_MILLIS = 5_000L
    private val CAPTURE_TIMEOUT = 10.seconds
}
