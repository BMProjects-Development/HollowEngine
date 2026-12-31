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

/** Editable channels and history shared by standalone files and embedded timelines. */
open class EditableAnimation(
    initial: AnimationAsset,
    val history: UndoHistory,
) {
    var animation by mutableStateOf(initial)
        private set
    private var saved = initial
    open val readOnly get() = false
    private var modified by mutableStateOf(false)
    open val isModified get() = modified

    private val changes = ChangeSignal()
    val revision: Int get() = changes.version

    fun edit(mergeKey: String? = null, recorded: Boolean = true, label: UndoLabel? = null, change: (AnimationAsset) -> AnimationAsset) {
        if (readOnly) return

        val previous = animation
        val next = change(previous)
        if (next == previous) return

        if (recorded) history.record(SnapshotStep(this, label ?: UndoLabel.EDIT, previous, { animation }, ::restore), mergeKey)
        apply(next)
    }

    fun beginGesture() = history.begin()

    fun endGesture() = history.commit()

    fun cancelGesture() = history.rollback()

    private fun restore(snapshot: AnimationAsset) = apply(snapshot)

    private fun apply(next: AnimationAsset) {
        animation = next
        modified = next != saved
        changes.markChanged()
    }

    internal fun replace(asset: AnimationAsset) {
        saved = asset
        apply(asset)
    }

    open fun markSaved() {
        saved = animation
        modified = false
    }
}

class HollowIdeAnimationDocument(
    bytes: ByteArray,
    private val locked: Boolean = false,
    history: UndoHistory = UndoHistory(),
    private val sourceId: String = "",
) : EditableAnimation(AnimationAsset.EMPTY, history), HollowIdeFileDocument {
    var error by mutableStateOf<String?>(null)
        private set
    private var original = ByteArray(0)
    private var editorState: Any? = null
    override val readOnly get() = locked || error != null
    override val isModified get() = super<EditableAnimation>.isModified

    init {
        load(bytes)
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> editorState(create: () -> T): T = (editorState as? T) ?: create().also { editorState = it }

    override fun markSaved() = super<EditableAnimation>.markSaved()
    override fun encode(): ByteArray = if (readOnly) original.copyOf() else AnimationFormat.write(animation)

    override fun reload(bytes: ByteArray) {
        if (!readOnly && bytes.contentEquals(AnimationFormat.write(animation))) return
        history.clear()
        load(bytes)
    }

    private fun load(bytes: ByteArray) {
        original = bytes.copyOf()
        try {
            replace(AnimationFormat.read(original).relativeTo(sourceId))
            error = null
        } catch (e: Exception) {
            replace(AnimationAsset.EMPTY)
            error = e.message ?: e::class.simpleName
            HollowEngine.LOGGER.warn("Could not read animation: {}", error)
        }
    }
}
