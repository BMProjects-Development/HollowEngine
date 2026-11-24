package ru.hollowhorizon.hollowengine.client.ui.ide.files

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ru.hollowhorizon.hollowengine.client.history.SnapshotStep
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.*
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.eulerRotationXyz
import ru.hollowhorizon.hollowengine.common.vfx.*
import java.util.*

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
    internal var onNodeEdit: ((address: SceneAddress, before: VfxNodeSpec, after: VfxNodeSpec) -> Unit)? = null

    override fun edit(mergeKey: String?, recorded: Boolean, label: UndoLabel?, change: (VfxEffect) -> VfxEffect) {
        if (readOnly) return
        val previous = effect
        val next = change(previous)
        if (next == previous) return
        val beforeSpecs = snapshotSpecs()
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
            onNodeEdit?.let { listener -> notifyChangedNodes(beforeSpecs, listener) }
        }
    }

    internal fun editScene(edit: SceneEdit, mergeKey: String? = null): Boolean {
        if (readOnly) return false
        val listener = onNodeEdit
        val editListener = onEdit
        val beforeSpecs = if (listener != null) snapshotSpecs() else null
        val previous = if (editListener != null) effect else null
        if (!document.edit(edit, mergeKey)) return false
        if (previous != null) editListener?.invoke(previous, effect)
        if (beforeSpecs != null) notifyChangedNodes(beforeSpecs, checkNotNull(listener))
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
        val clock = existing?.second ?: VfxComponent(timeline = VfxTimelineSpec())
        val beforeTimeline = clock.timeline ?: VfxTimelineSpec()
        val nextTimeline = change(beforeTimeline)
        if (existing != null && nextTimeline == beforeTimeline) return
        val beforePrefab = document.prefab
        val enabled = existing?.let { root.componentEnabled(it.first) } ?: true
        val previousData = existing?.let { root.editComponentData(it.first, false) }
        val nextData = SceneComponentData.encode(clock.copy(timeline = nextTimeline), enabled)
        document.edit(SceneEdit.Component(root.address, clockId, previousData, nextData), recorded = false)
        if (recorded && document.prefab != beforePrefab) {
            history.record(
                SnapshotStep(
                    this,
                    label ?: UndoLabel.EDIT,
                    beforePrefab,
                    { document.prefab },
                    document::rebuildFromPrefab
                ),
                mergeKey,
            )
        }
    }

    internal fun editNodeCurves(
        address: SceneAddress,
        settingsBinding: UUID?,
        curves: List<VfxNodeCurve>,
        recorded: Boolean = false,
    ) {
        if (readOnly) return
        val target = node(address) ?: return
        val entry = target.components.entries.firstOrNull { it.value is VfxCurves }
        val retained = (entry?.value as? VfxCurves)?.tracks.orEmpty()
            .filter { it.binding != null && it.binding != settingsBinding }
        val combined = retained + curves
        if (combined.isEmpty()) {
            if (entry != null) writeComponent(target, entry.key, null, recorded = recorded)
        } else {
            val enabled = entry?.let { target.componentEnabled(it.key) } ?: true
            writeComponent(target, entry?.key ?: UUID.randomUUID(), VfxCurves(combined), enabled, recorded = recorded)
        }
    }

    internal fun editNodePose(
        address: SceneAddress,
        transform: VfxTransform,
        mergeKey: String? = null,
        label: UndoLabel? = null,
    ) {
        if (readOnly) return
        val target = node(address) ?: return
        val beforeSpec = VfxBranch.nodeSpec(target)
        if (beforeSpec.transform == transform) return
        val beforePrefab = document.prefab
        try {
            val pose = TrsTransformF().setCompositionOf(
                transform.position,
                eulerRotationXyz(transform.rotation),
                transform.scale,
            )
            document.edit(
                SceneEdit.Pose(target.address, target.editPoseData(), SceneTreeData.writePose(pose)),
                recorded = false,
            )
            val settingsId = VfxBranch.settingsBinding(target)
            val stored = settingsId?.let { target.component(it) as? VfxNodeSpec }
            if (stored != null && stored.transform.rotation != transform.rotation) {
                writeComponent(
                    target,
                    settingsId,
                    stored.withCommon(transform = VfxTransform(rotation = transform.rotation)),
                    target.componentEnabled(settingsId),
                    recorded = false,
                )
            }
        } catch (failure: Exception) {
            document.rebuildFromPrefab(beforePrefab)
            throw failure
        }
        val afterSpec = node(address)?.let(VfxBranch::nodeSpec) ?: beforeSpec.withCommon(transform = transform)
        if (document.prefab != beforePrefab) {
            history.record(
                SnapshotStep(
                    this,
                    label ?: UndoLabel.EDIT,
                    beforePrefab,
                    { document.prefab },
                    document::rebuildFromPrefab
                ),
                mergeKey,
            )
        }
        onNodeEdit?.invoke(address, beforeSpec, afterSpec)
    }

    internal fun editNodeSettings(
        address: SceneAddress,
        spec: VfxNodeSpec,
        mergeKey: String? = null,
        label: UndoLabel? = null,
    ) {
        if (readOnly) return
        val target = node(address) ?: return
        val beforeSpec = VfxBranch.nodeSpec(target)
        val beforePrefab = document.prefab
        try {
            val owner = target.parent ?: root
            if (target.createdId != null && spec.name.isNotBlank() && spec.name != target.name && owner.children.none { it !== target && it.name == spec.name }) {
                document.edit(SceneEdit.Rename(target.address, target.name, spec.name), recorded = false)
            }
            if (target.enabled != spec.enabled) {
                document.edit(SceneEdit.Enable(target.address, target.enabled, spec.enabled), recorded = false)
            }
            if (beforeSpec.transform != spec.transform) {
                val pose = TrsTransformF().setCompositionOf(
                    spec.transform.position,
                    eulerRotationXyz(spec.transform.rotation),
                    spec.transform.scale,
                )
                document.edit(
                    SceneEdit.Pose(target.address, target.editPoseData(), SceneTreeData.writePose(pose)),
                    recorded = false,
                )
            }
            val settingsId = VfxBranch.settingsBinding(target)
            if (settingsId != null) {
                val local = spec.withCommon(
                    name = "",
                    enabled = true,
                    transform = VfxTransform(rotation = spec.transform.rotation),
                    children = emptyList(),
                )
                if (target.component(settingsId) != local) {
                    writeComponent(target, settingsId, local, target.componentEnabled(settingsId), recorded = false)
                }
            }
            val nextMesh = VfxBranch.mesh(spec)
            if (VfxBranch.mesh(beforeSpec) != nextMesh) {
                val binding = VfxBranch.meshBinding(target)
                if (binding != null) {
                    val previous = target.component(binding) as Mesh
                    writeComponent(
                        target,
                        binding,
                        nextMesh?.copy(material = previous.material),
                        target.componentEnabled(binding),
                        recorded = false,
                    )
                }
            }
        } catch (failure: Exception) {
            document.rebuildFromPrefab(beforePrefab)
            throw failure
        }
        val afterSpec = node(address)?.let(VfxBranch::nodeSpec) ?: spec
        if (document.prefab != beforePrefab) {
            history.record(
                SnapshotStep(
                    this,
                    label ?: UndoLabel.EDIT,
                    beforePrefab,
                    { document.prefab },
                    document::rebuildFromPrefab
                ),
                mergeKey,
            )
            onNodeEdit?.invoke(address, beforeSpec, afterSpec)
        }
    }

    internal fun addChildNode(parent: SceneAddress?, spec: VfxNodeSpec): SceneAddress? {
        if (readOnly) return null
        val owner = (parent?.let(::node) ?: root)
        val beforePrefab = document.prefab
        if (VfxBranch.clockBinding(root) == null) {
            editTimeline(recorded = false) { it }
        }
        val taken = owner.children.mapTo(HashSet()) { it.name }
        val (id, tag) = encodeVfxBranch(spec, taken)
        if (!document.edit(SceneEdit.Branch(owner.address, id, null, tag), recorded = false)) {
            document.rebuildFromPrefab(beforePrefab)
            return null
        }
        if (document.prefab != beforePrefab) {
            history.record(
                SnapshotStep(this, UndoLabel.EDIT, beforePrefab, { document.prefab }, document::rebuildFromPrefab),
                null,
            )
        }
        return SceneAddress(id)
    }

    internal fun duplicateNode(address: SceneAddress): SceneAddress? {
        if (readOnly) return null
        val source = node(address) ?: return null
        val owner = source.parent ?: return null
        val beforePrefab = document.prefab
        val taken = owner.children.mapTo(HashSet()) { it.name }
        val (copyId, tag) = cloneVfxBranch(source, taken)
        if (!document.edit(SceneEdit.Branch(owner.address, copyId, null, tag), recorded = false)) {
            document.rebuildFromPrefab(beforePrefab)
            return null
        }
        val authored = VfxBranch.children(owner).filter { it.createdId != null }
        val copyNode = root.scene.resolve(SceneAddress(copyId))
        if (copyNode != null && copyNode in authored) {
            val anchorIndex = authored.indexOf(source)
            val reordered = authored.filter { it !== copyNode }.toMutableList()
            val insertAt = if (anchorIndex >= 0) (anchorIndex + 1).coerceAtMost(reordered.size) else reordered.size
            reordered.add(insertAt, copyNode)
            val nextPrefab = reorderBranches(document.prefab, reordered.map { PrefabOpEditor.relativePath(root, it) })
            if (nextPrefab != document.prefab) document.rebuildFromPrefab(nextPrefab)
        }
        if (document.prefab != beforePrefab) {
            history.record(
                SnapshotStep(this, UndoLabel.EDIT, beforePrefab, { document.prefab }, document::rebuildFromPrefab),
                null,
            )
        }
        return SceneAddress(copyId)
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
        val beforePrefab = document.prefab
        val nextPrefab = reorderBranches(beforePrefab, reordered.map { PrefabOpEditor.relativePath(root, it) })
        if (nextPrefab == beforePrefab) return false
        document.rebuildFromPrefab(nextPrefab)
        history.record(
            SnapshotStep(this, UndoLabel.EDIT, beforePrefab, { document.prefab }, document::rebuildFromPrefab),
            null,
        )
        return true
    }

    internal fun moveNode(address: SceneAddress, targetParent: SceneAddress?, index: Int? = null): Boolean {
        if (readOnly) return false
        val target = node(address)?.takeIf { it.createdId != null } ?: return false
        val oldParent = target.parent ?: return false
        val nextParent = (targetParent?.let(::node) ?: root)
        var ancestor: SceneObject? = nextParent
        while (ancestor != null) {
            if (ancestor === target) return false
            ancestor = ancestor.parent
        }
        val beforePrefab = document.prefab
        try {
            if (oldParent !== nextParent) {
                if (nextParent.children.any { it !== target && it.name == target.name }) {
                    val taken = HashSet<String>()
                    nextParent.children.mapTo(taken) { it.name }
                    oldParent.children.filter { it !== target }.mapTo(taken) { it.name }
                    document.edit(
                        SceneEdit.Rename(target.address, target.name, uniqueName(target.name, taken)),
                        recorded = false,
                    )
                }
                if (!document.edit(
                        SceneEdit.Move(target.address, oldParent.address, nextParent.address),
                        recorded = false
                    )
                ) {
                    document.rebuildFromPrefab(beforePrefab)
                    return false
                }
            }
            if (index != null) {
                val authored = VfxBranch.children(nextParent).filter { it.createdId != null }.toMutableList()
                val from = authored.indexOf(target)
                val clamped = index.coerceIn(0, (authored.size - if (from >= 0) 1 else 0).coerceAtLeast(0))
                if (from >= 0 && from != clamped) {
                    authored.removeAt(from)
                    authored.add(clamped, target)
                    val reordered = reorderBranches(
                        document.prefab,
                        authored.map { PrefabOpEditor.relativePath(root, it) },
                    )
                    if (reordered != document.prefab) document.rebuildFromPrefab(reordered)
                }
            }
        } catch (failure: Exception) {
            document.rebuildFromPrefab(beforePrefab)
            return false
        }
        if (document.prefab == beforePrefab) return false
        history.record(
            SnapshotStep(this, UndoLabel.EDIT, beforePrefab, { document.prefab }, document::rebuildFromPrefab),
            null,
        )
        return true
    }

    internal fun removeNode(address: SceneAddress): Boolean {
        if (readOnly) return false
        val target = node(address) ?: return false
        val owner = target.parent ?: return false
        val childId = target.createdId ?: return false
        return editScene(SceneEdit.Branch(owner.address, childId, target.editBranchData(false), null))
    }

    private fun writeComponent(
        owner: SceneObject,
        id: UUID,
        value: Any?,
        enabled: Boolean = true,
        recorded: Boolean = false,
    ) {
        if (owner.component(id) == value && (value == null || owner.componentEnabled(id) == enabled)) return
        var previous = owner.editComponentData(id, false)
        val next = value?.let { checkNotNull(SceneComponentData.encode(it, enabled)) }
        if (value != null && owner.component(id)?.let { it::class != value::class } == true) {
            document.edit(SceneEdit.Component(owner.address, id, previous, null), recorded = recorded)
            previous = null
        }
        document.edit(SceneEdit.Component(owner.address, id, previous, next), recorded = recorded)
    }

    private fun snapshotSpecs(): Map<SceneAddress, VfxNodeSpec> {
        val snapshot = LinkedHashMap<SceneAddress, VfxNodeSpec>()
        fun visit(owner: SceneObject) {
            for (child in VfxBranch.children(owner)) {
                snapshot[child.address] = VfxBranch.nodeSpec(child)
                visit(child)
            }
        }
        visit(root)
        return snapshot
    }

    private fun notifyChangedNodes(
        before: Map<SceneAddress, VfxNodeSpec>,
        listener: (SceneAddress, VfxNodeSpec, VfxNodeSpec) -> Unit,
    ) {
        fun visit(owner: SceneObject) {
            for (child in VfxBranch.children(owner)) {
                val previous = before[child.address]
                if (previous != null) {
                    val current = VfxBranch.nodeSpec(child)
                    if (current != previous) listener(child.address, previous, current)
                }
                visit(child)
            }
        }
        visit(root)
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
