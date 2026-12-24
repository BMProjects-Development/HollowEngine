package ru.hollowhorizon.hollowengine.client.ui.ide

import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeyChord
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/** Two short Shift taps without another key in between. */
internal class DoubleShiftGesture {
    private var pressedKey: Int? = null
    private var pressedAt = Duration.ZERO
    private var lastTap: Duration? = null

    fun key(key: Int, action: Int, modifiers: Int, now: Duration = start.elapsedNow()): Boolean {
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
                if (pressedKey != key || now - pressedAt > tapWindow) {
                    reset()
                    return false
                }
                pressedKey = null
                val previous = lastTap
                if (previous != null && pressedAt - previous <= tapWindow) {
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
        val start = TimeSource.Monotonic.markNow()
        val tapWindow = 350.milliseconds
    }
}
