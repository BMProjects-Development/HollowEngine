package ru.hollowhorizon.hollowengine.client.ui.ide.files

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ru.hollowhorizon.hollowengine.client.history.SnapshotStep
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.vfx.*
import java.util.*

/** Author-time state of one [SceneObject] reported to the timeline after an edit. */
internal data class VfxNodeSnapshot(
    val name: String,
    val enabled: Boolean,
    val transform: VfxTransform,
    val spec: VfxNodeSpec?,
)

/** Edits a `.vfx` [ScenePrefab] or wraps an open `.prefab` [HollowIdePrefabDocument] for VFX authoring. */
class HollowIdeVfxDocument private constructor(
    internal val prefabDocument: HollowIdePrefabDocument,
    private val ownsDocument: Boolean,
) : HollowIdeFileDocument {
    constructor(bytes: ByteArray) : this(
        HollowIdePrefabDocument(byteArrayOf(), ClientSceneContext(preserveUnresolvedBindings = true)),
        ownsDocument = true,
    ) {
        load(bytes)
    }

    internal constructor(document: HollowIdePrefabDocument) : this(document, ownsDocument = false)

    internal val root: SceneObject get() = prefabDocument.root
    internal val diagnostics get() = prefabDocument.diagnostics
    internal val prefab get() = prefabDocument.prefab

    var error by mutableStateOf<String?>(null)
        private set
    private var original = ByteArray(0)
    override val readOnly: Boolean get() = error != null || prefabDocument.readOnly
    val history get() = prefabDocument.history
    override val isModified: Boolean get() = !history.isAtSaved
    val revision: Int get() = prefabDocument.revision
    private var editorState: Any? = null

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> editorState(create: () -> T): T = (editorState as? T) ?: create().also { editorState = it }

    /** Auto-keying observes author edits, while timeline writes already have their own history. */
    internal var onNodeEdit: ((address: SceneAddress, before: VfxNodeSnapshot, after: VfxNodeSnapshot) -> Unit)? = null

    fun beginGesture() = history.begin()
    fun endGesture() = history.commit()
    override fun encode(): ByteArray = if (readOnly) original.copyOf() else prefabDocument.encode()

    internal fun editScene(edit: SceneEdit, mergeKey: String? = null, recorded: Boolean = true): Boolean {
        if (readOnly) return false
        val listener = onNodeEdit.takeIf { recorded }
        val target = when (edit) {
            is SceneEdit.Pose, is SceneEdit.Enable, is SceneEdit.Rename, is SceneEdit.Component ->
                if (listener != null) node(edit.target) else null
            else -> null
        }
        val before = target?.let(::snapshotNode)
        if (!prefabDocument.edit(edit, mergeKey, recorded)) return false
        if (listener != null && before != null) {
            val after = node(edit.target)?.let(::snapshotNode) ?: return true
            if (after != before) listener(edit.target, before, after)
        }
        return true
    }

    internal fun node(address: SceneAddress): SceneObject? = root.scene.resolve(address)

    internal fun canEditStructure(address: SceneAddress): Boolean = node(address)?.createdId != null

    internal fun timelineSpec(): VfxTimelineSpec = VfxBranch.clock(root)?.timeline ?: VfxTimelineSpec()

    internal fun editTimeline(
        mergeKey: String? = null,
        recorded: Boolean = true,
        label: UndoLabel? = null,
        change: (VfxTimelineSpec) -> VfxTimelineSpec,
    ) {
        if (readOnly) return
        val existing = VfxBranch.clockBinding(root)
        val clockId = existing?.first ?: VfxBranch.clockId
        val clock = existing?.second ?: VfxComponent()
        val beforeTimeline = clock.timeline
        val nextTimeline = change(beforeTimeline)
        if (existing != null && nextTimeline == beforeTimeline) return
        val beforePrefab = prefabDocument.prefab
        val enabled = existing?.let { root.componentEnabled(it.first) } ?: true
        prefabDocument.setComponent(root, clockId, clock.copy(timeline = nextTimeline), enabled)
        if (recorded && prefabDocument.prefab != beforePrefab) {
            recordSnapshot(beforePrefab, label, mergeKey)
        }
    }

    internal fun editNodeCurves(
        address: SceneAddress,
        settingsBinding: UUID?,
        curves: List<VfxNodeCurve>,
    ) {
        if (readOnly) return
        val target = node(address) ?: return
        prefabDocument.writeNodeCurves(target, settingsBinding, curves)
    }

    internal fun renameNode(address: SceneAddress, name: String, recorded: Boolean = true): Boolean {
        if (readOnly) return false
        val trimmed = name.trim()
        val target = node(address)?.takeIf { it.createdId != null } ?: return false
        if (trimmed.isEmpty() || trimmed == target.name) return false
        val owner = target.parent ?: return false
        if (owner.children.any { it !== target && it.isPersistent == target.isPersistent && it.name == trimmed }) return false
        return editScene(
            SceneEdit.Rename(address, target.name, trimmed),
            mergeKey = "rename:${address.keyString()}",
            recorded = recorded,
        )
    }

    internal fun setNodeEnabled(address: SceneAddress, enabled: Boolean): Boolean {
        if (readOnly) return false
        val target = node(address) ?: return false
        if (target.enabled == enabled) return false
        return editScene(SceneEdit.Enable(address, target.enabled, enabled))
    }

    internal fun editNodePose(
        address: SceneAddress,
        transform: VfxTransform,
        mergeKey: String? = null,
        label: UndoLabel? = null,
    ) {
        if (readOnly) return
        val target = node(address) ?: return
        val before = snapshotNode(target)
        if (before.transform == transform) return
        val beforePrefab = prefabDocument.prefab
        try {
            prefabDocument.batch { prefabDocument.applyNodePose(target, transform) }
        } catch (failure: Exception) {
            prefabDocument.rebuildFromPrefab(beforePrefab)
            throw failure
        }
        val after = node(address)?.let(::snapshotNode) ?: before.copy(transform = transform)
        if (prefabDocument.prefab != beforePrefab) {
            recordSnapshot(beforePrefab, label, mergeKey)
            onNodeEdit?.invoke(address, before, after)
        }
    }

    internal fun editNodeSpec(
        address: SceneAddress,
        spec: VfxNodeSpec,
        mergeKey: String? = null,
        label: UndoLabel? = null,
    ) {
        if (readOnly) return
        val target = node(address) ?: return
        val before = snapshotNode(target)
        val beforePrefab = prefabDocument.prefab
        try {
            prefabDocument.batch { prefabDocument.applyNodeSpec(target, before.spec, spec) }
        } catch (failure: Exception) {
            prefabDocument.rebuildFromPrefab(beforePrefab)
            throw failure
        }
        val after = node(address)?.let(::snapshotNode) ?: before.copy(spec = spec)
        if (prefabDocument.prefab != beforePrefab) {
            recordSnapshot(beforePrefab, label, mergeKey)
            onNodeEdit?.invoke(address, before, after)
        }
    }

    internal fun addGroupNode(parent: SceneAddress?, preferredName: String = "Group"): SceneAddress? {
        if (readOnly) return null
        val owner = parent?.let(::node) ?: root
        val beforePrefab = prefabDocument.prefab
        val created = try {
            prefabDocument.batch {
                ensureClock()
                prefabDocument.createVfxGroup(owner, preferredName)
            }
        } catch (_: Exception) {
            prefabDocument.rebuildFromPrefab(beforePrefab)
            return null
        }
        if (prefabDocument.prefab != beforePrefab) recordSnapshot(beforePrefab)
        return created.address
    }

    internal fun addChildNode(
        parent: SceneAddress?,
        spec: VfxNodeSpec,
        name: String? = null,
        transform: VfxTransform = VfxBranch.defaultTransform(spec),
        defaultChildren: List<Pair<String, () -> VfxNodeSpec>> = VfxBranch.defaultChildren(spec),
    ): SceneAddress? {
        if (readOnly) return null
        val owner = parent?.let(::node) ?: root
        val beforePrefab = prefabDocument.prefab
        val created = try {
            prefabDocument.batch {
                ensureClock()
                prefabDocument.createVfxBranch(owner, spec, name, transform, defaultChildren)
            }
        } catch (_: Exception) {
            prefabDocument.rebuildFromPrefab(beforePrefab)
            return null
        }
        if (prefabDocument.prefab != beforePrefab) recordSnapshot(beforePrefab)
        return created.address
    }

    private fun ensureClock() {
        if (VfxBranch.clockBinding(root) == null) editTimeline(recorded = false) { it }
    }

    internal fun duplicateNode(address: SceneAddress): SceneAddress? {
        if (readOnly) return null
        val source = node(address) ?: return null
        val owner = source.parent ?: return null
        val beforePrefab = prefabDocument.prefab
        val copyNode = try {
            prefabDocument.batch { prefabDocument.cloneVfxBranch(owner, source) }
        } catch (_: Exception) {
            prefabDocument.rebuildFromPrefab(beforePrefab)
            return null
        }
        val copyAddress = copyNode.address
        val authored = VfxBranch.children(owner).filter { it.createdId != null }
        if (copyNode in authored) {
            val anchorIndex = authored.indexOf(source)
            val reordered = authored.filter { it !== copyNode }.toMutableList()
            val insertAt = if (anchorIndex >= 0) (anchorIndex + 1).coerceAtMost(reordered.size) else reordered.size
            reordered.add(insertAt, copyNode)
            val nextPrefab = reorderBranches(prefabDocument.prefab, reordered.map { PrefabOpEditor.relativePath(root, it) })
            if (nextPrefab != prefabDocument.prefab) prefabDocument.rebuildFromPrefab(nextPrefab)
        }
        if (prefabDocument.prefab != beforePrefab) recordSnapshot(beforePrefab)
        return copyAddress
    }

    internal fun shiftNode(address: SceneAddress, offset: Int): Boolean {
        if (readOnly || offset == 0) return false
        val target = node(address)?.takeIf { it.createdId != null } ?: return false
        val owner = target.parent ?: return false
        val authored = VfxBranch.children(owner).filter { it.createdId != null }
        val from = authored.indexOf(target)
        val to = (from + offset).coerceIn(0, authored.lastIndex)
        if (from < 0 || to == from) return false
        val reordered = authored.toMutableList()
        reordered.removeAt(from)
        reordered.add(to, target)
        val beforePrefab = prefabDocument.prefab
        val nextPrefab = reorderBranches(beforePrefab, reordered.map { PrefabOpEditor.relativePath(root, it) })
        if (nextPrefab == beforePrefab) return false
        prefabDocument.rebuildFromPrefab(nextPrefab)
        recordSnapshot(beforePrefab)
        return true
    }

    internal fun moveNode(address: SceneAddress, targetParent: SceneAddress?, index: Int? = null): Boolean {
        if (readOnly) return false
        val target = node(address)?.takeIf { it.createdId != null } ?: return false
        val oldParent = target.parent ?: return false
        val nextParent = targetParent?.let(::node) ?: root
        var ancestor: SceneObject? = nextParent
        while (ancestor != null) {
            if (ancestor === target) return false
            ancestor = ancestor.parent
        }
        val beforePrefab = prefabDocument.prefab
        try {
            prefabDocument.batch {
                if (oldParent !== nextParent) {
                    if (nextParent.children.any { it !== target && it.name == target.name }) {
                        val taken = HashSet<String>()
                        nextParent.children.mapTo(taken) { it.name }
                        oldParent.children.filter { it !== target }.mapTo(taken) { it.name }
                        renameNode(address, uniqueName(target.name, taken), recorded = false)
                    }
                    if (!prefabDocument.moveNode(target, nextParent)) {
                        prefabDocument.rebuildFromPrefab(beforePrefab)
                        return@batch false
                    }
                }
                true
            } || return false
            if (index != null) {
                val authored = VfxBranch.children(nextParent).filter { it.createdId != null }.toMutableList()
                val from = authored.indexOf(target)
                val clamped = index.coerceIn(0, (authored.size - if (from >= 0) 1 else 0).coerceAtLeast(0))
                if (from >= 0 && from != clamped) {
                    authored.removeAt(from)
                    authored.add(clamped, target)
                    val reordered = reorderBranches(
                        prefabDocument.prefab,
                        authored.map { PrefabOpEditor.relativePath(root, it) },
                    )
                    if (reordered != prefabDocument.prefab) prefabDocument.rebuildFromPrefab(reordered)
                }
            }
        } catch (_: Exception) {
            prefabDocument.rebuildFromPrefab(beforePrefab)
            return false
        }
        if (prefabDocument.prefab == beforePrefab) return false
        recordSnapshot(beforePrefab)
        return true
    }

    internal fun removeNode(address: SceneAddress): Boolean {
        if (readOnly) return false
        val target = node(address)?.takeIf { it.createdId != null } ?: return false
        val beforePrefab = prefabDocument.prefab
        if (!prefabDocument.removeNode(target)) return false
        recordSnapshot(beforePrefab)
        return true
    }

    private fun snapshotNode(node: SceneObject): VfxNodeSnapshot =
        VfxNodeSnapshot(node.name, node.enabled, VfxBranch.nodeTransform(node), VfxBranch.surfaceSpec(node))

    internal fun attachAutoKeys(before: ScenePrefab) {
        if (prefab != before) history.attach(prefabSnapshot(before, UndoLabel.EDIT))
    }

    private fun recordSnapshot(beforePrefab: ScenePrefab, label: UndoLabel? = null, mergeKey: String? = null) {
        history.record(prefabSnapshot(beforePrefab, label ?: UndoLabel.EDIT), mergeKey)
    }

    private fun prefabSnapshot(before: ScenePrefab, label: UndoLabel) =
        SnapshotStep(this, label, before, { prefab }, prefabDocument::rebuildFromPrefab)

    override fun reload(bytes: ByteArray) {
        if (!readOnly && bytes.contentEquals(encode())) return
        load(bytes)
    }

    override fun markSaved() {
        history.breakMerge()
        history.markSaved()
    }

    override fun close() {
        if (ownsDocument) prefabDocument.close()
    }

    private fun load(bytes: ByteArray) {
        original = bytes.copyOf()
        error = runCatching {
            val prefab = VfxBranch.read(bytes)
            prefabDocument.reload(prefab.bytes())
            history.clear()
            history.markSaved()
        }.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
    }
}
