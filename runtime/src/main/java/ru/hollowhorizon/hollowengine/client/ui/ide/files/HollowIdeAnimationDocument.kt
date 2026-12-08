package ru.hollowhorizon.hollowengine.client.ui.ide.files

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.history.SnapshotStep
import ru.hollowhorizon.hollowengine.client.history.UndoHistory
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.ui.ChangeSignal
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileDocument
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.animation.AnimationFormat

/**
 * An open `.anim` (or legacy `.montage`) file: one [AnimationAsset] the editor rewrites whole.
 */
class HollowIdeAnimationDocument(
    bytes: ByteArray,
    private val locked: Boolean = false,
    val history: UndoHistory = UndoHistory(),
) : HollowIdeFileDocument {
    var montage by mutableStateOf(AnimationAsset.EMPTY)
        private set

    /** What went wrong reading the file, or null when it read fine. */
    var error by mutableStateOf<String?>(null)
        private set

    private var original: String = ""

    override val readOnly: Boolean get() = locked || error != null

    override var isModified by mutableStateOf(false)
        private set

    private val changes = ChangeSignal()
    val revision: Int get() = changes.version

    private var editorState: Any? = null

    init {
        load(bytes)
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> editorState(create: () -> T): T = (editorState as? T) ?: create().also { editorState = it }

    fun edit(mergeKey: String? = null, recorded: Boolean = true, label: UndoLabel? = null, change: (AnimationAsset) -> AnimationAsset) {
        if (readOnly) return

        val previous = montage
        val next = change(previous)
        if (next == previous) return

        if (recorded) history.record(SnapshotStep(this, label ?: UndoLabel.EDIT, previous, { montage }, ::restore), mergeKey)
        apply(next)
    }

    fun beginGesture() = history.begin()

    fun endGesture() = history.commit()

    private fun restore(snapshot: AnimationAsset) = apply(snapshot)

    private fun apply(next: AnimationAsset) {
        montage = next
        isModified = true
        changes.markChanged()
    }

    override fun encode(): ByteArray = if (readOnly) original.toByteArray() else AnimationFormat.write(montage).toByteArray()

    override fun reload(bytes: ByteArray) {
        if (!readOnly && bytes.toString(Charsets.UTF_8) == AnimationFormat.write(montage)) return
        history.clear()
        load(bytes)
        isModified = false
        changes.markChanged()
    }

    override fun markSaved() {
        isModified = false
    }

    private fun load(bytes: ByteArray) {
        original = bytes.toString(Charsets.UTF_8)
        try {
            montage = AnimationFormat.read(original)
            error = null
        } catch (e: Exception) {
            montage = AnimationAsset.EMPTY
            error = e.message ?: e::class.simpleName
            HollowEngine.LOGGER.warn("Could not read animation: {}", error)
        }
    }
}
