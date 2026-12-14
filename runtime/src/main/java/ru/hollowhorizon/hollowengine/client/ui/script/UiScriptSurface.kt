package ru.hollowhorizon.hollowengine.client.ui.script

import net.minecraft.client.Minecraft
import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.render.MinecraftUiRenderer
import ru.hollowhorizon.hollowengine.common.ui.UiContent
import ru.hollowhorizon.hollowengine.common.ui.UiData
import ru.hollowhorizon.hollowengine.common.ui.UiScope

/**
 * A composed piece of scripted UI drawn over the HUD. Each overlay owns its own surface so one
 * overlay recomposing never drags the others through a frame build with it.
 */
class UiScriptSurface(
    content: UiContent,
    override val data: UiData,
    override val sessionId: Int?,
    private val interactive: Boolean,
    private val rebuildEveryFrame: Boolean,
    exitDuration: Long,
    private val onSend: ((CompoundTag) -> Unit)?,
    private val onClose: () -> Unit,
) : UiScope {
    private val surface = HollowUiSurface()
    private val renderer = MinecraftUiRenderer()
    private val exit = UiExitWindow(exitDuration)

    private val input = UiHudInput(surface.runtime) { acceptsInput }

    init {
        surface.setContent {
            if (rebuildEveryFrame) LocalUiFrameTimeNanos.current
            content(this@UiScriptSurface)
        }
    }

    override fun send(payload: CompoundTag) {
        onSend?.invoke(payload)
    }

    override fun close() = onClose()

    override val isClosing: Boolean get() = exit.isClosing

    /**
     * Starts the exit animation, after which the overlay no longer takes input and the host drops it
     * once [isExitFinished]. False when the overlay declares no exit duration and should go at once.
     */
    fun dismiss(): Boolean {
        if (!exit.begin()) return false
        surface.isClosing = true
        return true
    }

    val isExitFinished: Boolean get() = exit.isFinished()

    /** An overlay on its way out keeps drawing but stops answering the player. */
    private val acceptsInput: Boolean get() = interactive && !exit.isClosing

    val cursor: UiCursorShape get() = surface.runtime.cursor

    fun render(nowNanos: Long) {
        val window = Minecraft.getInstance().window
        val width = window.guiScaledWidth.toFloat()
        val height = window.guiScaledHeight.toFloat()
        if (width <= 0f || height <= 0f) return
        if (rebuildEveryFrame) surface.advanceFrameTime(nowNanos)
        val (px, py) = if (acceptsInput) input.currentPointer(width, height) else (-1f to -1f)
        renderer.render(surface.frame(width, height, px, py, nowNanos))
        exit.markDrawn()
    }

    fun mouseMoved(x: Float, y: Float) = input.mouseMoved(x, y)

    fun mousePressed(x: Float, y: Float, button: Int, action: Int) = input.mousePressed(x, y, button, action)

    fun mouseScrolled(x: Float, y: Float, scrollX: Double, scrollY: Double) = input.mouseScrolled(x, y, scrollX, scrollY)

    fun keyPressed(key: Int, scanCode: Int, action: Int, modifiers: Int) = input.keyPressed(key, scanCode, action, modifiers)

    fun charTyped(codePoint: Int, modifiers: Int) = input.charTyped(codePoint, modifiers)

    /** Releases GPU and composition resources; call when the overlay stops being shown. */
    fun dispose() {
        renderer.close()
        surface.close()
    }
}
