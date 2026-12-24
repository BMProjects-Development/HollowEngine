package ru.hollowhorizon.hollowengine.client.ui.ide

import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.HollowUiRuntime

internal interface IdeWindowActions {
    fun beforeInput()
    fun onFocus()
    fun onUnhandledKey(key: Int, modifiers: Int)
    fun cancelInteraction(): Boolean
    val navigation: IdeNavigationController
}

/** Keyboard dispatch shared by the main editor and detached GLFW windows. */
internal class IdeWindowInput(private val actions: IdeWindowActions) {
    private val doubleShift = DoubleShiftGesture()

    fun reset() = doubleShift.reset()

    fun key(runtime: HollowUiRuntime, key: Int, scanCode: Int, action: Int, modifiers: Int, game: Boolean = false): Boolean {
        val pressed = action == GLFW.GLFW_PRESS
        if (game) reset()
        if (!game && doubleShift.key(key, action, modifiers)) {
            actions.beforeInput()
            actions.navigation.openSearchEverywhere()
            return true
        }
        if (!pressed && action != GLFW.GLFW_REPEAT) return !game
        if (game && !(pressed && key == GLFW.GLFW_KEY_ESCAPE)) return false
        actions.beforeInput()
        if (pressed && actions.navigation.handleNavigationKey(key, modifiers)) return true
        if (pressed && key == GLFW.GLFW_KEY_ESCAPE && actions.cancelInteraction()) return true
        if (runtime.keyPressed(key, scanCode, modifiers, repeat = !pressed)) return true
        if (!game && pressed) actions.onUnhandledKey(key, modifiers)
        return !game
    }
}
