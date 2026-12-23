package ru.hollowhorizon.hollowengine.client.ui.ide

import ru.hollowhorizon.hollowengine.client.ui.docking.DockItem
import ru.hollowhorizon.hollowengine.client.ui.docking.DockingState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class IdeNavigationHistoryTest {
    @Test
    fun `history crosses declarations and dock windows in both directions`() {
        val history = IdeNavigationHistory()
        val dock = DockingState()
        val call = IdeNavigationPoint("script", "script.kt", caret = 10)
        val declaration = call.copy(caret = 120)
        val console = IdeNavigationPoint("console")
        val other = IdeNavigationPoint("other", "other.kt", caret = 40)
        var current = call
        dock.open(DockItem(call.itemId, "Script"))
        var restoring = false
        dock.onFocusChanged = { previous, _ ->
            if (!restoring && current.itemId == previous) history.record(current)
        }

        history.record(current)
        current = declaration
        dock.open(DockItem(console.itemId, "Console"))
        current = console
        dock.open(DockItem(other.itemId, "Other"))
        current = other

        fun step(direction: IdeNavigationDirection, expected: IdeNavigationPoint) {
            val target = history.target(direction, current)
            assertEquals(expected, target)
            restoring = true
            dock.focus(expected.itemId)
            restoring = false
            history.complete(direction, expected, current, restored = true)
            current = expected
            assertEquals(expected.itemId, dock.focusedItemId)
        }

        step(IdeNavigationDirection.BACK, console)
        step(IdeNavigationDirection.BACK, declaration)
        step(IdeNavigationDirection.BACK, call)
        assertNull(history.target(IdeNavigationDirection.BACK, current))
        step(IdeNavigationDirection.FORWARD, declaration)
        step(IdeNavigationDirection.FORWARD, console)
        step(IdeNavigationDirection.FORWARD, other)
        assertNull(history.target(IdeNavigationDirection.FORWARD, current))
    }

    @Test
    fun `deleted targets are skipped and a new jump clears forward history`() {
        val history = IdeNavigationHistory()
        val first = IdeNavigationPoint("first", caret = 10)
        val deleted = IdeNavigationPoint("deleted", caret = 42)
        val current = IdeNavigationPoint("current", caret = 3)
        history.record(first)
        history.record(deleted)
        assertEquals(deleted, history.target(IdeNavigationDirection.BACK, current))
        history.complete(IdeNavigationDirection.BACK, deleted, current, restored = false)
        assertEquals(first, history.target(IdeNavigationDirection.BACK, current))
        history.complete(IdeNavigationDirection.BACK, first, current, restored = true)
        assertEquals(current, history.target(IdeNavigationDirection.FORWARD, first))
        history.record(first.copy(caret = 20))
        assertNull(history.target(IdeNavigationDirection.FORWARD, first))
    }
}
