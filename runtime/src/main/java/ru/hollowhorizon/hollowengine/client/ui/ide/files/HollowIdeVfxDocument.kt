package ru.hollowhorizon.hollowengine.client.ui.ide.files

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ru.hollowhorizon.hollowengine.client.history.SnapshotStep
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxEditing
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.editEffect
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxEffect

/** Specialized fields write ordinary prefab operations, including overrides of inherited nodes. */
class HollowIdeVfxDocument(bytes: ByteArray) : HollowIdeFileDocument, VfxEditing {
    private val document = HollowIdePrefabDocument(byteArrayOf(), SceneContext.CLIENT_DATA)
    internal val root: SceneObject get() = document.root
    internal val diagnostics get() = document.diagnostics
    internal val prefab get() = document.prefab
    private var projectedRevision = -1
    private var projected = VfxEffect.EMPTY
    override val effect: VfxEffect
        get() {
            if (projectedRevision != revision) {
                projected = if (VfxBranch.clock(root) == null) VfxEffect.EMPTY else VfxBranch.project(root)
                projectedRevision = revision
            }
            return projected
        }

    var error by mutableStateOf<String?>(null)
        private set
    private var original = bytes.copyOf()
    override val readOnly: Boolean get() = error != null || document.readOnly
    override val history get() = document.history
    override val isModified: Boolean get() = !history.isAtSaved
    val revision: Int get() = document.revision
    private var editorState: Any? = null

    init {
        load(bytes)
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> editorState(create: () -> T): T = (editorState as? T) ?: create().also { editorState = it }

    /** Auto-keying observes author edits, while timeline writes already have their own history. */
    var onEdit: ((before: VfxEffect, after: VfxEffect) -> Unit)? = null

    override fun edit(mergeKey: String?, recorded: Boolean, label: UndoLabel?, change: (VfxEffect) -> VfxEffect) {
        if (readOnly) return
        val previous = effect
        val next = change(previous)
        if (next == previous) return
        val before = document.prefab
        try {
            document.editEffect(previous, next)
        } catch (failure: Exception) {
            document.rebuildFromPrefab(before)
            throw failure
        }
        if (recorded) {
            history.record(
                SnapshotStep(this, label ?: UndoLabel.EDIT, before, { document.prefab }, document::rebuildFromPrefab),
                mergeKey,
            )
            onEdit?.invoke(previous, effect)
        }
    }

    internal fun editScene(edit: SceneEdit, mergeKey: String? = null): Boolean {
        val previous = effect
        if (readOnly || !document.edit(edit, mergeKey)) return false
        onEdit?.invoke(previous, effect)
        return true
    }

    override fun canEditStructure(id: String): Boolean = node(id)?.createdId != null

    internal fun node(id: String): SceneObject? {
        fun find(owner: SceneObject): SceneObject? {
            for (child in VfxBranch.children(owner)) {
                if (VfxBranch.alias(child) == id) return child
                find(child)?.let { return it }
            }
            return null
        }
        return find(root)
    }

    override fun beginGesture() = history.begin()
    override fun endGesture() = history.commit()
    override fun encode(): ByteArray = if (readOnly) original.copyOf() else document.encode()

    override fun reload(bytes: ByteArray) {
        if (!readOnly && bytes.contentEquals(encode())) return
        load(bytes)
    }

    override fun markSaved() {
        history.breakMerge()
        history.markSaved()
    }

    override fun close() = document.close()

    private fun load(bytes: ByteArray) {
        original = bytes.copyOf()
        error = runCatching {
            val prefab = VfxBranch.read(bytes)
            document.reload(prefab.bytes())
            history.clear()
            history.markSaved()
        }.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
        projectedRevision = -1
    }
}
