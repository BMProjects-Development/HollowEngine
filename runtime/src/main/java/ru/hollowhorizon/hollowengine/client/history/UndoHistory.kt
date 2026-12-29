package ru.hollowhorizon.hollowengine.client.history

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Undo and redo for one thing being edited: a file, the world, a text field.
 */
class UndoHistory(
    private val limit: Int = DEFAULT_LIMIT,
    private val budget: Int = Int.MAX_VALUE,
    private val mergeWindowNanos: Long = MERGE_WINDOW_NANOS,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    /** One value, so a reader on the composition thread never sees steps and position disagree. */
    private var state by mutableStateOf(State(emptyList(), 0, 0))

    val steps: List<UndoStep> get() = state.steps

    /** How many of [steps] are done. */
    val position: Int get() = state.position

    val canUndo: Boolean get() = state.position > 0
    val canRedo: Boolean get() = state.position < state.steps.size

    /** A transient preview can consume Undo without moving the saved history cursor. */
    var cancelPreview: (() -> Boolean)? = null

    /** Whether everything is as it was at the last [markSaved]. */
    val isAtSaved: Boolean get() = state.position == state.saved

    private var transaction: Transaction? = null
    private var lastMergeKey: String? = null
    private var lastRecordNanos = 0L

    /**
     * Remembers [step], done just now. Inside a transaction it waits for the [commit]; otherwise it folds into
     * the step before when both carry [mergeKey] and came close enough together.
     */
    fun record(step: UndoStep, mergeKey: String? = null) {
        transaction?.let {
            it.steps += step
            return
        }

        val now = nanoTime()
        val current = state
        val last = current.steps.lastOrNull()?.takeIf { current.position == current.steps.size }
        val merges =
            last != null && mergeKey != null && mergeKey == lastMergeKey && now - lastRecordNanos <= mergeWindowNanos
        lastMergeKey = mergeKey
        lastRecordNanos = now

        val merged = if (merges) last.merge(step) else null
        if (merged != null) {
            replaceLast(merged)
            return
        }
        push(step)
    }

    /**
     * Makes [step] a part of the newest step, as something an edit changed besides itself, so one undo takes both
     * back; the newest step still merges with the next edit. Inside a transaction it joins that instead.
     */
    fun attach(step: UndoStep) {
        transaction?.let {
            it.attached += step
            return
        }
        val current = state
        val last = current.steps.lastOrNull()?.takeIf { current.position == current.steps.size } ?: return push(step)
        replaceLast(JoinedStep.join(last, step))
    }

    /** Starts a step that everything recorded until the matching [commit] belongs to. Transactions nest. */
    fun begin(label: UndoLabel? = null) {
        val open = transaction
        if (open != null) open.depth++ else transaction = Transaction(label)
    }

    fun commit() {
        val open = transaction ?: return
        if (--open.depth > 0) return
        transaction = null
        lastMergeKey = null
        val step = open.build() ?: return
        if (!step.isEmpty) push(step)
    }

    /** Ends the open transaction, however deep it is, taking back all it recorded; none of it stays in the history. */
    fun rollback() {
        val open = transaction ?: return
        transaction = null
        lastMergeKey = null
        (open.steps + open.attached).asReversed().forEach { it.undo() }
    }

    inline fun <R> transaction(label: UndoLabel? = null, block: () -> R): R {
        begin(label)
        try {
            return block()
        } finally {
            commit()
        }
    }

    /** Takes back the newest done step; one that can no longer be taken is dropped and the one before tried. */
    fun undo(): Boolean {
        if (transaction != null) return false
        if (cancelPreview?.invoke() == true) return true
        lastMergeKey = null
        while (state.position > 0) {
            val index = state.position - 1
            if (state.steps[index].undo()) {
                state = state.copy(position = index)
                return true
            }
            drop(index)
        }
        return false
    }

    fun redo(): Boolean {
        if (transaction != null) return false
        lastMergeKey = null
        while (state.position < state.steps.size) {
            val index = state.position
            if (state.steps[index].redo()) {
                state = state.copy(position = index + 1)
                return true
            }
            drop(index)
        }
        return false
    }

    /** Undoes or redoes until [target] steps are done, as a click in the history window asks. */
    fun moveTo(target: Int) {
        while (state.position > target) if (!undo()) break
        while (state.position < target) if (!redo()) break
    }

    /** Keeps the next edit from folding into the last one, as when the caret moves between two words. */
    fun breakMerge() {
        lastMergeKey = null
    }

    fun markSaved() {
        breakMerge()
        state = state.copy(saved = state.position)
    }

    fun clear() {
        transaction = null
        lastMergeKey = null
        state = State(emptyList(), 0, 0)
    }

    /** Forgets every step [predicate] picks, done or not, as when what they change was changed elsewhere. */
    fun removeAll(predicate: (UndoStep) -> Boolean) {
        val current = state
        val kept = ArrayList<UndoStep>(current.steps.size)
        var position = current.position
        var saved = current.saved
        for (index in current.steps.indices.reversed()) {
            val step = current.steps[index]
            if (predicate(step)) {
                if (index < current.position) position--
                if (index < current.saved) saved--
            } else {
                kept += step
            }
        }
        if (kept.size == current.steps.size) return
        kept.reverse()
        state = State(kept, position, saved)
    }

    private fun push(step: UndoStep) {
        val current = state
        val saved = if (current.saved > current.position) UNKNOWN else current.saved
        store(current.steps.take(current.position) + step, saved)
    }

    private fun replaceLast(step: UndoStep) {
        val current = state
        val saved = if (current.saved == current.position) UNKNOWN else current.saved
        store(current.steps.dropLast(1) + step, saved)
    }

    /** Apply both limits after every edit of the history, retaining at least its newest step. */
    private fun store(steps: List<UndoStep>, saved: Int) {
        var cost = steps.sumOf { it.cost.toLong() }
        var dropped = 0
        while (steps.size - dropped > 1 && (steps.size - dropped > limit || cost > budget)) {
            cost -= steps[dropped++].cost
        }
        state = State(
            if (dropped == 0) steps else steps.drop(dropped),
            steps.size - dropped,
            if (saved < dropped) UNKNOWN else saved - dropped,
        )
    }

    private fun drop(index: Int) {
        val current = state
        fun shift(at: Int) = if (at > index) at - 1 else at
        val saved = if (current.saved == UNKNOWN) UNKNOWN else shift(current.saved)
        state = State(current.steps.filterIndexed { i, _ -> i != index }, shift(current.position), saved)
    }

    private data class State(val steps: List<UndoStep>, val position: Int, val saved: Int)

    private class Transaction(val label: UndoLabel?) {
        var depth = 1
        val steps = ArrayList<UndoStep>()

        /** What [attach] added: folded apart, so it does not split the steps it goes with. */
        val attached = ArrayList<UndoStep>()

        fun build(): UndoStep? {
            val folded = fold(steps) + fold(attached)
            return when (folded.size) {
                0 -> null
                1 if label == null -> folded.single()
                else -> CompositeStep(label ?: folded.first().label, folded)
            }
        }

        private fun fold(steps: List<UndoStep>): List<UndoStep> {
            val folded = ArrayList<UndoStep>()
            for (step in steps) {
                val merged = folded.lastOrNull()?.merge(step)
                if (merged != null) folded[folded.lastIndex] = merged else folded += step
            }
            return folded
        }
    }

    companion object {
        const val DEFAULT_LIMIT = 100
        const val MERGE_WINDOW_NANOS = 700_000_000L
        private const val UNKNOWN = -1
    }
}
