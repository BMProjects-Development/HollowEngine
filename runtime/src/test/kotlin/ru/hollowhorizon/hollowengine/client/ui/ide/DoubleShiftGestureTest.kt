package ru.hollowhorizon.hollowengine.client.ui.ide

import org.lwjgl.glfw.GLFW.*
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DoubleShiftGestureTest {
    private val gesture = DoubleShiftGesture()

    private fun press(key: Int, at: Long, modifiers: Int = GLFW_MOD_SHIFT) =
        gesture.key(key, GLFW_PRESS, modifiers, at * 1_000_000L)

    private fun release(key: Int, at: Long) = gesture.key(key, GLFW_RELEASE, 0, at * 1_000_000L)

    @Test
    fun `two short shift taps open search exactly once`() {
        assertFalse(press(GLFW_KEY_LEFT_SHIFT, 0))
        assertFalse(release(GLFW_KEY_LEFT_SHIFT, 80))
        assertFalse(press(GLFW_KEY_RIGHT_SHIFT, 180))
        assertTrue(release(GLFW_KEY_RIGHT_SHIFT, 240))
        assertFalse(press(GLFW_KEY_LEFT_SHIFT, 300))
        assertFalse(release(GLFW_KEY_LEFT_SHIFT, 360))
    }

    @Test
    fun `shift shortcuts long holds and slow taps do not open search`() {
        assertFalse(press(GLFW_KEY_LEFT_SHIFT, 0))
        assertFalse(press(GLFW_KEY_A, 20))
        assertFalse(release(GLFW_KEY_LEFT_SHIFT, 80))
        assertFalse(press(GLFW_KEY_LEFT_SHIFT, 100))
        assertFalse(release(GLFW_KEY_LEFT_SHIFT, 160))
        assertFalse(press(GLFW_KEY_LEFT_SHIFT, 200, GLFW_MOD_SHIFT or GLFW_MOD_CONTROL))
        assertFalse(release(GLFW_KEY_LEFT_SHIFT, 250))
        assertFalse(press(GLFW_KEY_LEFT_SHIFT, 300))
        assertFalse(release(GLFW_KEY_LEFT_SHIFT, 1000))
        assertFalse(press(GLFW_KEY_LEFT_SHIFT, 1100))
        assertFalse(release(GLFW_KEY_LEFT_SHIFT, 1150))
        assertFalse(press(GLFW_KEY_LEFT_SHIFT, 1600))
        assertFalse(release(GLFW_KEY_LEFT_SHIFT, 1650))
    }

    @Test
    fun `mouse or focus reset breaks the sequence`() {
        assertFalse(press(GLFW_KEY_LEFT_SHIFT, 0))
        assertFalse(release(GLFW_KEY_LEFT_SHIFT, 80))
        gesture.reset()
        assertFalse(press(GLFW_KEY_LEFT_SHIFT, 100))
        assertFalse(release(GLFW_KEY_LEFT_SHIFT, 150))
    }
}
