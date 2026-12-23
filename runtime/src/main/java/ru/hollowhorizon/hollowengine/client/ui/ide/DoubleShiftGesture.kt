package ru.hollowhorizon.hollowengine.client.ui.ide

import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeyChord

/** Recognition of two consecutive short presses of the “Shift” key without any intervening actions involving the keyboard or mouse. */
internal class DoubleShiftGesture {
    private var pressedKey: Int? = null
    private var pressedAt = 0L
    private var lastTap: Long? = null

    fun key(key: Int, action: Int, modifiers: Int, now: Long = System.nanoTime()): Boolean {
        val shift = key == GLFW.GLFW_KEY_LEFT_SHIFT || key == GLFW.GLFW_KEY_RIGHT_SHIFT
        if (!shift) {
            if (action != GLFW.GLFW_RELEASE) reset()
            return false
        }
        val otherModifiers = HollowKeyChord.normalize(modifiers) and GLFW.GLFW_MOD_SHIFT.inv()
        if (otherModifiers != 0) {
            reset()
            return false
        }
        when (action) {
            GLFW.GLFW_PRESS -> {
                if (pressedKey != null) {
                    reset()
                    return false
                }
                pressedKey = key
                pressedAt = now
            }

            GLFW.GLFW_RELEASE -> {
                if (pressedKey != key || now - pressedAt > TapWindowNanos) {
                    reset()
                    return false
                }
                pressedKey = null
                val previous = lastTap
                if (previous != null && pressedAt - previous <= TapWindowNanos) {
                    reset()
                    return true
                }
                lastTap = now
            }
        }
        return false
    }

    fun reset() {
        pressedKey = null
        lastTap = null
    }

    private companion object {
        const val TapWindowNanos = 350_000_000L
    }
}
