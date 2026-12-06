package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import java.util.*

/**
 * Node in a [Scene] hierarchy holding spatial transform, active/visible state, child tree, and components.
 * Prefab mount tracking ([SceneSourceMount]) and baseline provenance ([SceneNodeBaselines]) are stored
 * outside core nodes or allocated lazily only when used.
 */
class SceneObject internal constructor(
    override val scene: Scene,
    physicalParent: SceneObject?,
    name: String,
    /** Null for imported nodes, which are addressed by their path from the nearest created instance. */
    createdId: UUID?,
    occurrence: Int,
    internal val isSynthetic: Boolean = false,
    sceneSource: SceneSource? = null,
    val isPersistent: Boolean = true,
) : ComponentOwner {
    var createdId: UUID? = createdId
        private set

    internal var physicalParent: SceneObject? = physicalParent
        private set
    private var ownChildren: MutableList<SceneObject>? = null
    internal val physicalChildren: List<SceneObject> get() = ownChildren ?: emptyList()
    internal var childrenRevision: Int = 0
        private set
    internal var branchRevision: Int = 0
        private set

    private var visibleChildren: List<SceneObject>? = null
    private var childIndex: SceneChildIndex? = null
    private var componentState: SceneComponentStore? = null
    internal var observer: SceneObjectObserver? = null
        private set
    private val componentSet: SceneComponentStore
        get() = componentState ?: SceneComponentStore(this).also { componentState = it }

    internal var sourceMount: SceneSourceMount? = sceneSource?.let { src ->
        SceneSourceMount().apply { source = src }
    }

    /** Authored children; the snapshot is reused until the relevant subtree changes. */
    val children: List<SceneObject>
        get() = visibleChildren ?: buildList { collectVisibleChildren(this) }.also { visibleChildren = it }

    /** Moves between synthetic transforms preserve this logical parent. */
    var parent: SceneObject? = if (physicalParent?.isSynthetic == true) physicalParent.parent else physicalParent
        private set
    override val components: Map<UUID, Any> get() = componentState?.components ?: emptyMap()
    override fun component(id: UUID): Any? = componentState?.component(id)
    var name: String = name
        private set
    internal val occurrence: Int get() = occurrenceValue
    private var occurrenceValue: Int = occurrence
    val importedOccurrence: Int? get() = if (createdId == null) occurrenceValue else null
    /** The node's current local switch, including animation. */
    var enabled: Boolean = true
        private set

    internal var localVisible: Boolean = true
        private set

    /** Visibility including the node's ancestors. */
    var isVisible: Boolean
        get() = localVisible && !isRemoved && !scene.isClosed && physicalParent?.isVisible != false
        set(value) = scene.mutate {
            checkAttached()
            if (localVisible == value) return@mutate
            localVisible = value
            markBranchChanged(bumpSceneRevision = isPersistent)
            if (physicalParent?.isVisible != false) notifyBranchVisibility()
        }
    override var isRemoved: Boolean = false
        private set
    val isolatesChildren: Boolean get() = componentState?.isolatesChildren == true
    val isTemplate: Boolean get() = physicalParent?.let { it.isolatesChildren || it.isTemplate } == true
    private val childrenActive: Boolean get() = isActive && !isolatesChildren
    private val predictedChildrenActive: Boolean
        get() = isActive && componentState?.isolatesChildrenWhenActive != true

    private var activeChanged = false

    override var isActive: Boolean = physicalParent?.childrenActive ?: !scene.isClosed
        get() = !isRemoved && !scene.isClosed && field
        private set

    val sceneSource: SceneSource? get() = sourceMount?.source
    fun hasSourceCycle(source: SceneSource): Boolean = hasPrefabSourceCycle(source)

    /** Links or clears an external [SceneSource] (`.prefab` or model asset) on this node. */
    fun setSceneSource(source: SceneSource?) = updateSceneSource(source)

    /** Reloads the currently linked [sceneSource] from disk/registry while retaining local overrides. */
    fun reloadSceneSource() = reloadMountedSource()

    /** Breaks the link to [sceneSource], promoting all imported children and default components into regular authored data. */
    fun unpackSceneSource() = unpackMountedSource()

    private var worldTransformDirty: Boolean = true
    private var cachedWorldTransform: MutableMat4f? = null
    private var cachedWorldVersion: Int = 0
    private var inheritedVersion: Int = 0
    private var hasInheritedVersion: Boolean = false
    private var authoredTransformBackup: TrsTransformF? = null

    internal val worldVersion: Int
        get() {
            worldTransform
            return cachedWorldVersion
        }

    private val localTransformState = object : TrsTransformF() {
        override fun markDirty() {
            super.markDirty()
            authoredTransformBackup = null
            worldTransformDirty = true
            if (isPersistent) markBranchChanged()
        }

        fun markPoseDirty() {
            super.markDirty()
            worldTransformDirty = true
        }

        fun copyRuntime(value: TrsTransformF) {
            translation.set(value.translation)
            rotation.set(value.rotation)
            scale.set(value.scale)
            markPoseDirty()
        }
    }

    /** Local transform of this scene object. Use transform methods or call markDirty() after changing its mutable vectors directly. */
    val localTransform: TrsTransformF get() = localTransformState

    /**
     * Authored local transform kept separate from transient runtime posing (animation, constraints, IK).
     * Mutate [localTransform] for authored edits; do not mutate the returned transform directly.
     */
    val authoredLocalTransform: TrsTransformF
        get() = authoredTransformBackup ?: localTransformState

    internal val hasTransientPose: Boolean
        get() = authoredTransformBackup != null

    internal fun markPoseDirty() {
        localTransformState.markPoseDirty()
    }

    /** Captures the authored transform before an in-place transient pose write (animation, constraint, IK). */
    internal fun ensureTransientPoseBackup() {
        if (authoredTransformBackup == null) {
            authoredTransformBackup = TrsTransformF().set(localTransformState)
        }
    }

    /** Writes a transient runtime pose without mutating [authoredLocalTransform] or bumping scene revisions. */
    internal fun setTransientPose(value: TrsTransformF) {
        ensureTransientPoseBackup()
        if (!localTransformState.hasSamePoseAs(value)) {
            localTransformState.copyRuntime(value)
        }
    }

    /** Restores [localTransform] to [authoredLocalTransform] and clears the transient pose layer. */
    internal fun clearTransientPose() {
        val authored = authoredTransformBackup ?: return
        authoredTransformBackup = null
        if (!localTransformState.hasSamePoseAs(authored)) {
            localTransformState.copyRuntime(authored)
        }
    }

    /** Resets [localTransform] to a rest/baseline transform without bumping scene revisions or keeping stale backups. */
    internal fun setRuntimeTransform(value: TrsTransformF) {
        authoredTransformBackup = null
        if (!localTransformState.hasSamePoseAs(value)) {
            localTransformState.copyRuntime(value)
        }
    }

    /** Cached live view; copy it when the matrix must remain unchanged after later scene updates. */
    val worldTransform: Mat4f
        get() {
            val external = if (physicalParent == null) scene.transformParent else null
            if (external != null) {
                val version = external.version
                if (!hasInheritedVersion || version != inheritedVersion) {
                    inheritedVersion = version
                    hasInheritedVersion = true
                    worldTransformDirty = true
                }
            }
            val parentTransform = physicalParent?.worldTransform ?: external?.matrix
            val result = cachedWorldTransform ?: MutableMat4f().also { cachedWorldTransform = it }
            if (worldTransformDirty) {
                if (parentTransform == null) result.set(localTransform.matrixF)
                else result.set(parentTransform).mul(localTransform.matrixF)
                worldTransformDirty = false
                cachedWorldVersion++
                markChildrenWorldDirty()
            }
            return result
        }

    val address: SceneAddress
        get() {
            checkAttached()
            val segments = mutableListOf<ScenePathSegment>()
            var current = this
            while (current.createdId == null) {
                if (!current.isSynthetic) segments.add(ScenePathSegment(current.name, current.occurrenceValue))
                current = checkNotNull(current.physicalParent) { "Imported node has no created instance" }
            }
            return SceneAddress(checkNotNull(current.createdId), segments.asReversed())
        }

    internal fun markWorldDirty() {
        worldTransformDirty = true
    }

    internal fun markChildrenWorldDirty() {
        ownChildren?.forEach { it.markWorldDirty() }
    }

    internal fun markBranchChanged(bumpSceneRevision: Boolean = true) {
        var nonPersistentBranch = false
        var node: SceneObject? = this
        while (node != null) {
            if (!node.isPersistent) nonPersistentBranch = true
            node.branchRevision++
            node = node.physicalParent
        }
        if (bumpSceneRevision && !nonPersistentBranch) scene.markChanged()
    }

    fun rename(value: String) = scene.mutate {
        checkAttached()
        if (name == value) return@mutate
        val siblings = (parent?.children ?: scene.children).filter { it.isPersistent == isPersistent }
        requireUniqueName(siblings, value, this)
        val index = if (parent?.isPersistent == isPersistent) parent?.childIndex else null
        index?.remove(this)
        name = value
        occurrenceValue = 1
        index?.add(this)
        markBranchChanged(bumpSceneRevision = isPersistent)
    }

    fun create(name: String, id: UUID = UUID.randomUUID(), persistent: Boolean = true): SceneObject = scene.mutate {
        checkAttached()
        require(!persistent || isPersistent) { "Cannot create a persistent child under a non-persistent node" }
        requireUniqueName(children.filter { it.isPersistent == persistent }, name)
        scene.createObject(this, name, id, persistent = persistent).also(::addChild)
    }

    fun importChild(name: String): SceneObject = scene.mutate {
        checkAttached()
        require(name.isNotBlank()) { "Scene object name cannot be blank" }
        val siblings = children
        require(siblings.none { it.isPersistent == isPersistent && it.createdId != null && it.name == name }) {
            "Duplicate sibling name: $name"
        }
        val occ = (siblings.asSequence().filter { it.createdId == null && it.name == name }.maxOfOrNull { it.occurrenceValue }
            ?: 0) + 1
        scene.createObject(this, name, null, occ, persistent = isPersistent).also(::addChild)
    }

    fun setEnabled(value: Boolean) = scene.mutate {
        checkAttached()
        if (enabled == value) return@mutate
        enabled = value
        markBranchChanged(bumpSceneRevision = isPersistent)
        val failures = SceneFailures()
        refreshActivity(failures)
        failures.throwIfAny()
    }

    private fun notifyBranchVisibility() {
        notifyObserverActivity()
        ownChildren?.forEach { it.notifyBranchVisibility() }
    }

    /** Moves an authored child to another node in the same scene, keeping the child's local pose. */
    fun reparent(newParent: SceneObject) = scene.mutate {
        checkAttached()
        newParent.checkAttached()
        require(createdId != null && parent != null) { "Only authored children can be moved" }
        require(newParent.scene === scene && !newParent.isSynthetic) { "Invalid scene parent" }
        require(!isPersistent || newParent.isPersistent) { "Persistent node cannot be moved under a non-persistent node" }
        if (parent === newParent) return@mutate
        var ancestor: SceneObject? = newParent
        while (ancestor != null) {
            require(ancestor !== this) { "Cannot move a node below itself" }
            ancestor = ancestor.parent
        }
        requireUniqueName(newParent.children.filter { it.isPersistent == isPersistent }, name)
        unlinkForReconciliation()
        linkReconciled(newParent, name)
        val failures = SceneFailures()
        refreshActivity(failures)
        failures.throwIfAny()
    }

    fun remove() = scene.mutate {
        if (!isRemoved) {
            val failures = SceneFailures()
            removeInternal(failures)
            failures.throwIfAny()
        }
    }

    fun resolveAddress(address: SceneAddress): SceneObject? =
        if (address.instanceId == SceneAddress.SELF) enclosingSourceRoot().resolveRelative(address.importedPath)
        else scene.resolve(address)

    /** Builds a relative [SceneAddress.SELF] address from `this` root down to [target], or null if outside this subtree. */
    fun selfAddressOf(target: SceneObject): SceneAddress? {
        if (target === this) return SceneAddress.self()
        val segments = ArrayList<ScenePathSegment>()
        var current: SceneObject? = target
        while (current != null && current !== this) {
            if (!current.isSynthetic) segments += ScenePathSegment(current.name, current.importedOccurrence ?: 1)
            current = current.physicalParent
        }
        return if (current === this) SceneAddress(SceneAddress.SELF, segments.asReversed()) else null
    }

    /** Builds a [SceneAddress] from this node's enclosing source scope to [target], falling back to [target]'s address. */
    fun targetAddressOf(target: SceneObject): SceneAddress =
        enclosingSourceRoot().selfAddressOf(target) ?: target.address

    override fun attach(value: Any, id: UUID, enabled: Boolean, persistent: Boolean): UUID =
        componentSet.add(value, id, enabled, persistent).also {
            if (persistent) clearRemovedDefaultOnAttach(id)
        }

    override fun setComponent(id: UUID, value: Any, persist: Boolean) = componentSet.set(id, value, persist)
    override fun componentEnabled(id: UUID): Boolean = componentState?.enabled(id) == true
    override fun setComponentEnabled(id: UUID, enabled: Boolean, persist: Boolean) =
        componentSet.setEnabled(id, enabled, persist)
    override fun detach(id: UUID): Boolean = detachInternal(id, recordDefaultRemoval = true)

    internal fun detachInternal(id: UUID, recordDefaultRemoval: Boolean): Boolean {
        val wasPersistent = isComponentPersistent(id)
        if (componentState?.remove(id) != true) return false
        if (recordDefaultRemoval && wasPersistent) recordDefaultRemovalOnDetach(id)
        return true
    }

    internal fun restoreUnknown(value: Any, id: UUID) = componentSet.restoreUnknown(value, id)
    internal fun unknownComponents(): Map<UUID, Any> = componentState?.unknownComponents() ?: emptyMap()
    internal fun isComponentPersistent(id: UUID): Boolean = componentSet.isPersistent(id)
    internal fun persistedComponent(id: UUID): Any? = componentSet.persistedComponent(id)
    internal fun persistedComponentEnabled(id: UUID): Boolean = componentSet.persistedComponentEnabled(id)
    internal fun persistedComponents(): Map<UUID, Any> = componentSet.persistedComponents()
    internal fun componentLifecycle(id: UUID): ComponentLifecycle? = componentState?.lifecycle(id)
    internal fun removeComponentInMutation(id: UUID, failures: SceneFailures) {
        componentState?.removeInMutation(id, failures)
    }

    /** Detaches every `@LooseOnDeath` component on this node and its descendants. */
    internal fun stripLooseOnDeath() {
        for ((id, value) in components.entries.toList()) {
            if (ComponentDescriptorRegistry.isLooseOnDeath(value)) detach(id)
        }
        ownChildren?.toList()?.forEach { it.stripLooseOnDeath() }
    }

    internal fun observe(value: SceneObjectObserver) {
        checkAttached()
        check(observer == null) { "Scene object already has a runtime binding" }
        observer = value
    }

    internal fun unobserve(value: SceneObjectObserver) {
        if (observer === value) observer = null
    }

    internal fun notifyObserverActivity() {
        observer?.onActivityChanged(isActive)
    }

    internal fun unlinkForReconciliation() {
        checkNotNull(physicalParent).forgetChild(this)
    }

    internal fun linkReconciled(newParent: SceneObject, newName: String) {
        name = newName
        physicalParent = newParent
        parent = newParent
        newParent.addChild(this)
        markWorldDirty()
    }

    internal fun orderReconciledChildren(ordered: List<SceneObject>) {
        val children = ownChildren ?: return
        if (ordered.size < 2) return
        var next = 0
        var changed = false
        for (index in children.indices) {
            val child = children[index]
            if (child.createdId == null || !child.isPersistent) continue
            val expected = ordered[next++]
            if (child !== expected) {
                children[index] = expected
                changed = true
            }
        }
        if (changed) {
            childrenRevision++
            invalidateVisibleChildren()
            markBranchChanged()
        }
    }

    internal fun importedChild(segment: ScenePathSegment): SceneObject? =
        if (ownChildren.isNullOrEmpty()) null else index().imported[segment]

    internal fun moveWithinLogicalParent(newParent: SceneObject) = scene.mutate {
        checkAttached()
        newParent.checkAttached()
        require(newParent.scene === scene) { "Cannot move a node between scenes" }
        require(createdId == null && !isSynthetic) { "Only authored imported nodes can be moved" }
        val logicalParent = if (newParent.isSynthetic) newParent.parent else newParent
        require(logicalParent === parent) { "Moving a node must preserve its authored parent" }
        val previous = checkNotNull(physicalParent)
        if (previous !== newParent) {
            previous.forgetChild(this)
            physicalParent = newParent
            newParent.addChild(this)
            markWorldDirty()
            val failures = SceneFailures()
            refreshActivity(failures)
            failures.throwIfAny()
        }
    }

    internal fun importSynthetic(name: String): SceneObject = scene.mutate {
        checkAttached()
        scene.createObject(this, name, null, synthetic = true, persistent = isPersistent).also(::addChild)
    }

    internal fun importModelChild(segment: ScenePathSegment): SceneObject = scene.mutate {
        checkAttached()
        val index = (if (isSynthetic) checkNotNull(parent) else this).index()
        require(segment !in index.imported) { "Duplicate imported path segment: $segment" }
        require(segment.name !in index.createdNames) { "Duplicate sibling name: ${segment.name}" }
        scene.createObject(this, segment.name, null, segment.occurrence, persistent = isPersistent).also(::addChild)
    }

    internal fun promoteImportedToAuthored(id: UUID, targetName: String) {
        val oldSegment = ScenePathSegment(name, occurrenceValue)
        createdId = id
        name = targetName
        occurrenceValue = 1
        scene.registerAuthored(this, id)
        logicalOwner()?.childIndex?.promote(oldSegment, this)
    }

    internal fun uniqueAuthoredChildName(preferred: String): String {
        val existing = children.filter { it.createdId != null && it.isPersistent }.mapTo(HashSet()) { it.name }
        if (preferred !in existing) return preferred
        var index = 2
        while ("$preferred ($index)" in existing) index++
        return "$preferred ($index)"
    }

    internal fun forgetChild(child: SceneObject) {
        val children = ownChildren ?: return
        if (children.remove(child)) {
            if (children.isEmpty()) ownChildren = null
            childrenRevision++
            markBranchChanged(bumpSceneRevision = child.isPersistent)
            val logical = if (child.isSynthetic) null else logicalOwner()
            if (logical != null && child.isPersistent == logical.isPersistent) logical.childIndex?.remove(child)
            invalidateVisibleChildren()
        }
    }

    internal fun removeChildInMutation(failures: SceneFailures) = removeInternal(failures)

    internal fun removeInternal(failures: SceneFailures) {
        if (isRemoved) return
        ownChildren?.toList()?.asReversed()?.forEach { it.removeInternal(failures) }
        componentState?.finish(failures)
        failures.capture { observer?.onRemoved() }
        observer = null
        cachedWorldTransform = null
        authoredTransformBackup = null
        worldTransformDirty = true
        clearBaselines()
        isRemoved = true
        scene.forget(this)
    }

    internal fun refreshActivity(failures: SceneFailures) {
        updateBranchActivity()
        notifyBranchActivity(failures)
    }

    internal fun refreshChildrenActivity(failures: SceneFailures) {
        ownChildren?.forEach { it.updateBranchActivity() }
        if (childrenActive) ownChildren?.forEach { it.notifyBranchActivity(failures) }
        else ownChildren?.asReversed()?.forEach { it.notifyBranchActivity(failures) }
    }

    internal fun checkAttached() = check(!isRemoved && !scene.isClosed) { "Scene object has been removed" }

    internal fun isInBranch(root: SceneObject): Boolean {
        var cursor: SceneObject? = this
        while (cursor != null) {
            if (cursor === root) return true
            cursor = cursor.physicalParent
        }
        return false
    }

    private fun addChild(child: SceneObject) {
        val children = ownChildren ?: ArrayList<SceneObject>().also { ownChildren = it }
        children.add(child)
        childrenRevision++
        markBranchChanged(bumpSceneRevision = child.isPersistent)
        val logical = if (child.isSynthetic) null else logicalOwner()
        if (logical != null && child.isPersistent == logical.isPersistent) logical.childIndex?.add(child)
        invalidateVisibleChildren()
    }

    private fun logicalOwner(): SceneObject? = if (isSynthetic) parent else this

    private fun index(): SceneChildIndex = childIndex ?: SceneChildIndex(isPersistent).also { index ->
        children.forEach(index::add)
        childIndex = index
    }

    private fun invalidateVisibleChildren() {
        var current: SceneObject? = this
        while (current != null) {
            current.visibleChildren = null
            if (!current.isSynthetic) break
            current = current.physicalParent
        }
    }

    private fun collectVisibleChildren(result: MutableList<SceneObject>) {
        ownChildren?.forEach { child ->
            if (child.isSynthetic) child.collectVisibleChildren(result) else result.add(child)
        }
    }

    private fun updateBranchActivity() {
        val active = !isRemoved && !scene.isClosed && enabled && (physicalParent?.predictedChildrenActive ?: true)
        if (isActive == active) return
        isActive = active
        activeChanged = true
        ownChildren?.forEach { it.updateBranchActivity() }
    }

    private fun notifyBranchActivity(failures: SceneFailures) {
        if (!activeChanged) return
        activeChanged = false
        if (isActive) {
            componentState?.refresh(failures, true)
            failures.capture { observer?.onActivityChanged(true) }
            ownChildren?.forEach { it.notifyBranchActivity(failures) }
        } else {
            ownChildren?.asReversed()?.forEach { it.notifyBranchActivity(failures) }
            failures.capture { observer?.onActivityChanged(false) }
            componentState?.refresh(failures, false)
        }
    }
}
