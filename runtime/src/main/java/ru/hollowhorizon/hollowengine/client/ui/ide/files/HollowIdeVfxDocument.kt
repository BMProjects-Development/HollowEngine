package ru.hollowhorizon.hollowengine.client.ui.ide.files

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.history.SceneEditStep
import ru.hollowhorizon.hollowengine.client.history.SnapshotStep
import ru.hollowhorizon.hollowengine.client.history.UndoHistory
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxEditing
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxEffect
import java.util.*

/**
 * An open effect prefab. The specialized panels project the scene into their property model.
 */
class HollowIdeVfxDocument(bytes: ByteArray) : HollowIdeFileDocument, VfxEditing {
    private var scene = Scene(EditContext)
    internal var root = scene.create("effect")
        private set
    override var effect by mutableStateOf(VfxEffect.EMPTY)
        private set

    /** What went wrong reading the file, or null when it read fine. */
    var error by mutableStateOf<String?>(null)
        private set

    private var original = bytes.copyOf()

    override val readOnly: Boolean get() = error != null

    /**
     * Edits of the effect and of its timeline, in the order they were made. Restoring an effect keeps the
     * timeline as it is: the timeline's own steps put it back.
     */
    override val history = UndoHistory()

    override val isModified: Boolean
        get() = !history.isAtSaved

    var revision by mutableStateOf(0)
        private set

    private var editorState: Any? = null

    init {
        load(bytes)
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> editorState(create: () -> T): T = (editorState as? T) ?: create().also { editorState = it }

    /**
     * Told about every edit the author makes, once it is in; edits made without [edit]'s history, such
     * as the timeline writing its tracks back, are not reported. Auto-keying listens here.
     */
    var onEdit: ((before: VfxEffect, after: VfxEffect) -> Unit)? = null

    override fun edit(mergeKey: String?, recorded: Boolean, label: UndoLabel?, change: (VfxEffect) -> VfxEffect) {
        if (readOnly) return

        val previous = effect
        val next = change(previous)
        if (next == previous) return

        val before = if (recorded) snapshot() else null
        VfxBranch.replace(root, next)
        if (before != null) history.record(
            SnapshotStep(this, label ?: UndoLabel.EDIT, before, ::snapshot, ::restore),
            mergeKey
        )
        refresh()
        if (recorded) onEdit?.invoke(previous, effect)
    }

    internal fun editScene(edit: SceneEdit, mergeKey: String? = null): Boolean {
        val previous = effect
        if (edit == edit.inverse() || !applySceneEdit(edit)) return false
        history.record(SceneEditStep(this, UndoLabel.EDIT, edit.withResult(root, false), ::applySceneEdit), mergeKey)
        onEdit?.invoke(previous, effect)
        return true
    }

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

    private fun applySceneEdit(edit: SceneEdit): Boolean {
        if (readOnly || !runCatching { edit.applyTo(root) }.getOrDefault(false)) return false
        refresh()
        return true
    }

    override fun beginGesture() = history.begin()

    override fun endGesture() = history.commit()

    private fun snapshot(): CompoundTag = SceneTreeData.writeNode(root, syncOnly = false)

    private fun restore(snapshot: CompoundTag) {
        SceneTreeData.apply(root, snapshot, syncOnly = false)
        refresh()
    }

    private fun refresh() {
        effect = VfxBranch.project(root)
        revision++
    }

    override fun encode(): ByteArray = if (readOnly) original.copyOf() else ScenePrefab.capture(root).bytes()

    override fun reload(bytes: ByteArray) {
        if (!readOnly && bytes.contentEquals(encode())) return
        history.clear()
        scene.close()
        scene = Scene(EditContext)
        root = scene.create("effect")
        load(bytes)
        revision++
    }

    override fun markSaved() {
        history.breakMerge()
        history.markSaved()
    }

    override fun close() = scene.close()

    private fun load(bytes: ByteArray) {
        original = bytes.copyOf()
        try {
            VfxBranch.read(bytes).applyTo(root, syncOnly = false, preserveIds = true)
            effect = VfxBranch.project(root)
            error = null
            history.markSaved()
        } catch (e: Exception) {
            effect = VfxEffect.EMPTY
            error = e.message ?: e::class.simpleName
            HollowEngine.LOGGER.warn("Could not read effect: {}", error)
        }
    }

    private object EditContext : SceneContext {
        override val side = LogicalSide.CLIENT
        override fun createLifecycle(owner: ComponentOwner, id: UUID, value: Any): ComponentLifecycle? = null
    }
}
