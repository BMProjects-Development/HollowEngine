package ru.hollowhorizon.hollowengine.client.ui.ide.files

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.history.SnapshotStep
import ru.hollowhorizon.hollowengine.client.history.UndoHistory
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.history.UndoOwner
import ru.hollowhorizon.hollowengine.client.ui.ChangeSignal
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileDocument
import ru.hollowhorizon.hollowengine.common.models.Animator
import ru.hollowhorizon.hollowengine.common.models.AnimatorNbt

/**
 * An open `.animator` file: one [Animator] the editor rewrites whole. A file that could not be read stays as it is
 * on the disk and cannot be edited.
 */
class HollowIdeAnimatorDocument(
    bytes: ByteArray,
    private val locked: Boolean = false,
) : HollowIdeFileDocument, UndoOwner {
    var animator by mutableStateOf(Animator())
        private set

    /** What went wrong reading the file, or null when it read fine. */
    var error by mutableStateOf<String?>(null)
        private set

    private var original: ByteArray = bytes

    override val readOnly: Boolean get() = locked || error != null

    override var isModified by mutableStateOf(false)
        private set

    private val changes = ChangeSignal()

    /** Bumped on every accepted edit, for anything that wants to react without diffing the animator. */
    val revision: Int get() = changes.version

    /** What the editor keeps while the file stays open, such as where the view was, across tab switches. */
    private var editorState: Any? = null

    init {
        load(bytes)
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> editorState(create: () -> T): T = (editorState as? T) ?: create().also { editorState = it }

    override val history = UndoHistory()

    /**
     * Replaces the animator with what [change] makes of it, as a step called [label] in the history; edits
     * sharing [mergeKey] in quick succession, such as the frames of a drag, undo together.
     */
    fun edit(mergeKey: String? = null, label: UndoLabel? = null, change: (Animator) -> Animator) {
        if (readOnly) return
        val next = change(animator)
        if (next == animator) return

        history.record(SnapshotStep(this, label ?: UndoLabel.EDIT, animator, { animator }, ::apply), mergeKey)
        apply(next)
    }

    private fun apply(next: Animator) {
        animator = next
        isModified = true
        changes.markChanged()
    }

    override fun encode(): ByteArray {
        if (readOnly) return original
        return AnimatorNbt.write(animator)
    }

    override fun reload(bytes: ByteArray) {
        val before = animator
        val broken = error != null
        load(bytes)
        if (!broken && error == null && animator == before) return
        history.clear()
        isModified = false
        changes.markChanged()
    }

    override fun markSaved() {
        isModified = false
    }

    private fun load(bytes: ByteArray) {
        original = bytes
        try {
            animator = if (bytes.isEmpty()) Animator() else AnimatorNbt.read(bytes)
            error = null
        } catch (e: Exception) {
            animator = Animator()
            error = e.message ?: e::class.simpleName
            HollowEngine.LOGGER.warn("Could not read animator: {}", error)
        }
    }
}
