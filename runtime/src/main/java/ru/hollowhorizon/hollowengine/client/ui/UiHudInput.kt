package ru.hollowhorizon.hollowengine.client.ui

import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.scene.UiHudHost

/** Pointer capture and keyboard forwarding for a HUD surface in GUI coordinates. */
class UiHudInput(
    private val runtime: HollowUiRuntime,
    private val enabled: () -> Boolean,
) {
    private var pointerX = -1f
    private var pointerY = -1f
    private var activeButton: Int? = null

    /** Register only a frame that was actually drawn, above the regular HUD. */
    fun present(interactive: Boolean, freeCursor: Boolean) {
        UiHudHost.primary.present(this, interactive, freeCursor)
    }

    fun detach() = UiHudHost.primary.detach(this)

    fun captured(button: Int) = activeButton == button

    fun cancel() {
        activeButton = null
        runtime.releaseSubtree()
    }

    fun mouseMoved(x: Float, y: Float): Boolean {
        if (!enabled()) return false
        val dx = x - pointerX.coerceAtLeast(0f)
        val dy = y - pointerY.coerceAtLeast(0f)
        pointerX = x
        pointerY = y
        val button = activeButton ?: return false
        return runtime.mouseDragged(x, y, button, dx, dy, currentUiKeyModifiers())
    }

    fun mousePressed(x: Float, y: Float, button: Int, action: Int): Boolean {
        if (!enabled()) return false
        pointerX = x
        pointerY = y
        return when (action) {
            GLFW.GLFW_PRESS -> runtime.mouseClicked(x, y, button, currentUiKeyModifiers())
                .also { if (it) activeButton = button }

            GLFW.GLFW_RELEASE -> {
                if (activeButton != null && !captured(button)) return false
                activeButton = null
                runtime.mouseReleased(x, y, button, currentUiKeyModifiers())
            }

            else -> false
        }
    }

    fun mouseScrolled(x: Float, y: Float, scrollX: Double, scrollY: Double): Boolean {
        if (!enabled()) return false
        return runtime.mouseScrolled(x, y, scrollX.toFloat(), scrollY.toFloat(), currentUiKeyModifiers())
    }

    fun keyPressed(key: Int, scanCode: Int, action: Int, modifiers: Int): Boolean {
        if (!enabled()) return false
        if (action != GLFW.GLFW_PRESS && action != GLFW.GLFW_REPEAT) return false
        return runtime.keyPressed(key, scanCode, modifiers, repeat = action == GLFW.GLFW_REPEAT)
    }

    fun charTyped(codePoint: Int, modifiers: Int): Boolean {
        if (!enabled()) return false
        return runtime.charTyped(codePoint.toChar(), modifiers)
    }

    fun currentPointer(width: Float, height: Float): Pair<Float, Float> {
        if (pointerX >= 0f) return pointerX to pointerY
        return width / 2f to height / 2f
    }
}
