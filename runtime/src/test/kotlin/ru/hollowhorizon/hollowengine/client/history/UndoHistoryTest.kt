package ru.hollowhorizon.hollowengine.client.history

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UndoHistoryTest {
    private val log = ArrayList<String>()
    private var now = 0L

    private inner class Step(val name: String, val possible: Boolean = true, override val cost: Int = 1) : UndoStep {
        override val label = UndoLabel(name)

        override fun undo(): Boolean = possible.also { if (it) log += "undo $name" }

        override fun redo(): Boolean = possible.also { if (it) log += "redo $name" }
    }

    /** A value rewritten whole, the way documents record their edits. */
    private inner class Value(var current: String) {
        fun set(next: String, history: UndoHistory, mergeKey: String? = null) {
            history.record(SnapshotStep(this, UndoLabel("edit"), current, { current }, { current = it }), mergeKey)
            current = next
        }
    }

    private fun history(limit: Int = 100, budget: Int = Int.MAX_VALUE) =
        UndoHistory(limit, budget, mergeWindowNanos = 100, nanoTime = { now })

    @Test
    fun `undo skips and drops a step that can no longer be taken`() {
        val history = history()
        history.record(Step("a"))
        history.record(Step("gone", possible = false))
        history.record(Step("b"))

        assertTrue(history.undo())
        assertTrue(history.undo())
        assertEquals(listOf("undo b", "undo a"), log)
        assertEquals(listOf("a", "b"), history.steps.map { it.label.key })
        assertTrue(history.redo())
        assertEquals(1, history.position)
    }

    @Test
    fun `steps removed from the middle keep the position on the same step`() {
        val history = history()
        history.record(Step("a"))
        history.record(Step("b"))
        history.record(Step("c"))
        history.undo()

        history.removeAll { it.label.key == "a" }

        assertEquals(1, history.position)
        assertTrue(history.redo())
        assertEquals(listOf("undo c", "redo c"), log)
    }

    @Test
    fun `edits with one merge key fold only while they come quickly`() {
        val history = history()
        val value = Value("")
        value.set("a", history, "typing")
        now += 50
        value.set("ab", history, "typing")
        now += 500
        value.set("abc", history, "typing")

        assertEquals(2, history.steps.size)
        history.undo()
        assertEquals("ab", value.current)
        history.undo()
        assertEquals("", value.current)
        history.redo()
        history.redo()
        assertEquals("abc", value.current)
    }

    @Test
    fun `a transaction becomes one step, and none when it changed nothing`() {
        val history = history()
        val value = Value("start")
        history.transaction {
            value.set("dragging", history)
            value.set("dropped", history)
        }
        history.transaction {
            value.set("elsewhere", history)
            value.set("dropped", history)
        }

        assertEquals(1, history.steps.size)
        history.undo()
        assertEquals("start", value.current)
        history.redo()
        assertEquals("dropped", value.current)
    }

    @Test
    fun `steps of different owners in a transaction go back together, newest first`() {
        val history = history()
        history.transaction(UndoLabel("both")) {
            history.record(Step("a"))
            history.record(Step("b"))
        }

        assertEquals(listOf("both"), history.steps.map { it.label.key })
        history.undo()
        history.redo()
        assertEquals(listOf("undo b", "undo a", "redo a", "redo b"), log)
    }

    @Test
    fun `the budget drops the oldest steps but never the newest`() {
        val history = history(budget = 10)
        history.record(Step("a", cost = 6))
        history.record(Step("b", cost = 6))
        history.record(Step("huge", cost = 50))

        assertEquals(listOf("huge"), history.steps.map { it.label.key })
    }

    @Test
    fun `the saved mark follows undo, redo and a new branch`() {
        val history = history()
        history.record(Step("a"))
        history.markSaved()
        assertTrue(history.isAtSaved)

        history.undo()
        assertFalse(history.isAtSaved)
        history.redo()
        assertTrue(history.isAtSaved)

        history.undo()
        history.record(Step("b"))
        assertFalse(history.isAtSaved)
        history.undo()
        assertFalse(history.isAtSaved)
    }

    @Test
    fun `saving separates two edits even inside the merge window`() {
        val history = history()
        val value = Value("")
        value.set("a", history, "typing")
        history.markSaved()
        now += 10
        value.set("ab", history, "typing")

        assertFalse(history.isAtSaved)
        assertTrue(history.undo())
        assertEquals("a", value.current)
        assertTrue(history.isAtSaved)
        assertTrue(history.redo())
        assertEquals("ab", value.current)
        assertFalse(history.isAtSaved)
    }

    @Test
    fun `attaching to a saved step invalidates the unreachable saved state`() {
        val history = history()
        val value = Value("a")
        val related = Value("x")
        value.set("b", history)
        history.markSaved()
        history.attach(SnapshotStep(related, UndoLabel("related"), related.current, { related.current }, { related.current = it }))
        related.current = "y"

        assertFalse(history.isAtSaved)
        assertTrue(history.undo())
        assertEquals("a", value.current)
        assertEquals("x", related.current)
        assertFalse(history.isAtSaved)
        assertTrue(history.redo())
        assertEquals("b", value.current)
        assertEquals("y", related.current)
        assertFalse(history.isAtSaved)
    }

    @Test
    fun `attaching a step enforces the same budget as recording one`() {
        val history = history(budget = 10)
        history.record(Step("older", cost = 4))
        history.markSaved()
        history.record(Step("main", cost = 4))
        history.attach(Step("attached", cost = 4))

        assertEquals(listOf("main"), history.steps.map { it.label.key })
        assertFalse(history.isAtSaved)
        assertTrue(history.undo())
        assertTrue(history.isAtSaved)
        assertEquals(listOf("undo attached", "undo main"), log)
    }

    @Test
    fun `merging a growing step cannot exceed the budget by keeping older steps`() {
        class GrowingStep(override val cost: Int) : UndoStep {
            override val label = UndoLabel("growing")
            override fun undo() = true
            override fun redo() = true
            override fun merge(next: UndoStep): UndoStep? =
                if (next is GrowingStep) GrowingStep(cost + next.cost) else null
        }
        val history = history(budget = 10)
        history.record(Step("older", cost = 4))
        history.record(GrowingStep(4), "grow")
        now += 10
        history.record(GrowingStep(4), "grow")

        assertEquals(listOf("growing"), history.steps.map { it.label.key })
        assertEquals(8, history.steps.single().cost)
    }

    @Test
    fun `the budget cannot overflow when two large costs are added`() {
        val history = history()
        history.record(Step("older", cost = Int.MAX_VALUE))
        history.record(Step("newer", cost = 1))
        assertEquals(listOf("newer"), history.steps.map { it.label.key })
    }

    @Test
    fun `transaction and attachment costs do not overflow`() {
        val history = history(budget = 10)
        history.record(Step("older"))
        history.transaction {
            history.record(Step("large", cost = Int.MAX_VALUE))
            history.record(Step("extra"))
        }
        assertEquals(Int.MAX_VALUE, history.steps.single().cost)

        history.attach(Step("attached"))
        assertEquals(Int.MAX_VALUE, history.steps.single().cost)
    }

    @Test
    fun `removing several steps shifts both history cursors without losing the saved mark`() {
        val history = history()
        listOf("a", "b", "c").forEach { history.record(Step(it)) }
        history.markSaved()
        listOf("d", "e", "f").forEach { history.record(Step(it)) }
        history.moveTo(4)
        history.removeAll { it.label.key in setOf("a", "d", "f") }

        assertEquals(listOf("b", "c", "e"), history.steps.map { it.label.key })
        assertEquals(2, history.position)
        assertTrue(history.isAtSaved)
        assertTrue(history.redo())
        assertFalse(history.isAtSaved)
        assertTrue(history.undo())
        assertTrue(history.isAtSaved)
    }

    @Test
    fun `moving to a step undoes or redoes everything between`() {
        val history = history()
        history.record(Step("a"))
        history.record(Step("b"))
        history.record(Step("c"))

        history.moveTo(0)
        history.moveTo(2)

        assertEquals(2, history.position)
        assertEquals(listOf("undo c", "undo b", "undo a", "redo a", "redo b"), log)
    }

    @Test
    fun `an attached step is undone with the edit it goes with, which still merges on`() {
        val history = history()
        val value = Value("a")
        val held = Value("x")
        value.set("b", history, mergeKey = "typing")
        history.attach(SnapshotStep(held, UndoLabel("held"), held.current, { held.current }, { held.current = it }))
        held.current = "y"
        value.set("c", history, mergeKey = "typing")
        history.attach(SnapshotStep(held, UndoLabel("held"), held.current, { held.current }, { held.current = it }))
        held.current = "z"

        assertEquals(1, history.steps.size)
        assertTrue(history.undo())
        assertEquals("a", value.current)
        assertEquals("x", held.current)
        assertTrue(history.redo())
        assertEquals("c", value.current)
        assertEquals("z", held.current)
    }

    @Test
    fun `steps attached inside a transaction do not split the steps they go with`() {
        val history = history()
        val value = Value("a")
        val held = Value("x")
        history.transaction {
            listOf("b", "c").forEach { next ->
                value.set(next, history)
                history.attach(SnapshotStep(held, UndoLabel("held"), held.current, { held.current }, { held.current = it }))
                held.current = next.uppercase()
            }
        }

        assertEquals(1, history.steps.size)
        assertTrue(history.undo())
        assertEquals("a", value.current)
        assertEquals("x", held.current)
    }

    @Test
    fun `a rolled back transaction leaves the value as it was and nothing in the history`() {
        val history = history()
        val value = Value("a")
        value.set("b", history)

        history.begin()
        history.begin()
        value.set("c", history)
        value.set("d", history)
        history.rollback()

        assertEquals("b", value.current)
        assertEquals(1, history.steps.size)
        assertTrue(history.undo())
        assertEquals("a", value.current)
    }
}
