package ru.hollowhorizon.hollowengine.client.history

import ru.hollowhorizon.hollowengine.common.scene.SceneEdit

/** Undo applies the inverse only while the edit's target still holds the written value. */
internal class SceneEditStep(
    private val owner: Any,
    override val label: UndoLabel,
    private val edit: SceneEdit,
    private val apply: (SceneEdit) -> Boolean,
) : UndoStep {
    override val isEmpty: Boolean get() = edit == edit.inverse()
    override fun undo(): Boolean = apply(edit.inverse())
    override fun redo(): Boolean = apply(edit)

    override fun merge(next: UndoStep): UndoStep? {
        if (next !is SceneEditStep || next.owner !== owner) return null
        val target = if (edit is SceneEdit.Rename) edit.target.withLastSegment(edit.after) else edit.target
        if (next.edit.target != target) return null
        val subsequent = next.edit
        val combined = when (edit) {
            is SceneEdit.Pose if subsequent is SceneEdit.Pose && edit.after == subsequent.before -> edit.copy(after = subsequent.after)
            is SceneEdit.Component if subsequent is SceneEdit.Component &&
                    edit.id == subsequent.id && edit.after == subsequent.before -> edit.copy(after = subsequent.after)
            is SceneEdit.Rename if subsequent is SceneEdit.Rename && edit.after == subsequent.before ->
                edit.copy(after = subsequent.after)
            else -> return null
        }
        return SceneEditStep(owner, label, combined, apply)
    }
}
