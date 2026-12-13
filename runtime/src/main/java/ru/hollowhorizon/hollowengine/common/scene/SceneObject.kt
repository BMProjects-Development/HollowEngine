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

    /** Stable ID within the authored prefab, independent of the runtime path and placement UUID. */
    internal var authoredId: UUID? = null

    internal var physicalParent: SceneObject? = physicalParent
        private set
    private var ownChildren: MutableList<SceneObject>? = null
    internal val physicalChildren: List<SceneObject> get() = ownChildren ?: emptyList()

    private var visibleChildren: List<SceneObject>? = null
    private var childIndex: SceneChildIndex? = null
    internal var componentState: SceneComponentStore? = null
        private set
    internal var observer: SceneObjectObserver? = null
        private set
    private var removalListeners: MutableSet<() -> Unit>? = null

    internal fun onRemoval(listener: () -> Unit): AutoCloseable {
        check(!isRemoved)
        val listeners = removalListeners ?: linkedSetOf<() -> Unit>().also { removalListeners = it }
        listeners.add(listener)
        return AutoCloseable {
            listeners.remove(listener)
            if (listeners.isEmpty()) removalListeners = null
        }
    }

    internal val componentSet: SceneComponentStore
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
    private var enabledState: Boolean = true

    /**
     * Runtime local switch of this scene object; mutations affect [isActive] without triggering
     * persistence or network sync.
     */
    var enabled: Boolean
        get() = enabledState
        set(value) = scene.mutate {
            checkAttached()
            if (enabledState == value) return@mutate
            enabledState = value
            hierarchyChanged(false)
            val failures = SceneFailures()
            refreshActivity(failures)
            failures.throwIfAny()
        }

    /**
     * Saved/synced local switch of this scene object. Setting it updates [enabled] and notifies
     * persistence/sync observers; matching [defaultEnabled] automatically clears the override.
     */
    var persistedEnabled: Boolean
        get() = getPersistedEnabled()
        set(value) = setPersistedEnabledValue(value)

    /** Saved/synced enabled override, or `null` when this node matches its [defaultEnabled]. */
    val persistedEnabledOrNull: Boolean?
        get() = getPersistedEnabledOrNull()

    /** Clears any saved enabled override and restores [enabled] to [defaultEnabled]. */
    fun resetPersistedEnabled() = clearPersistedEnabled()

    internal fun applyEnabledState(value: Boolean) {
        enabledState = value
    }

    internal var localVisible: Boolean = true
        private set

    /** Visibility including the node's ancestors. */
    var isVisible: Boolean
        get() = localVisible && !isRemoved && !scene.isClosed && physicalParent?.isVisible != false
        set(value) = scene.mutate {
            checkAttached()
            if (localVisible == value) return@mutate
            localVisible = value
            hierarchyChanged(isPersistent)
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
    fun reloadSceneSource() {
        checkAttached()
        sceneSource?.location?.let(ScenePrefabs::parse)?.let { ScenePrefabs.invalidate(scene.context.side, it) }
        for (id in resolvedDependencies) ScenePrefabs.invalidate(scene.context.side, id)
        reloadMountedSource()
    }

    /** Breaks the link to [sceneSource], promoting all imported children and default components into regular authored data. */
    fun unpackSceneSource() = unpackMountedSource()

    private inner class WorldTransformCache {
        private var dirty = true
        private val matrix = MutableMat4f()

        fun markChanged() {
            if (dirty) return
            dirty = true
            ownChildren?.forEach { it.worldTransformCache.markChanged() }
        }

        fun get(): Mat4f {
            if (scene.hasExternalTransformParent) scene.syncExternalTransformParent()
            if (!dirty) return matrix
            val parentTransform = physicalParent?.worldTransform ?: scene.transformParent?.matrix
            if (parentTransform == null) matrix.set(localTransformState.matrixF)
            else matrix.set(parentTransform).mul(localTransformState.matrixF)
            dirty = false
            return matrix
        }
    }

    private val worldTransformCache = WorldTransformCache()

    private val localTransformState = object : TrsTransformF() {
        override fun markDirty() {
            super.markDirty()
            worldTransformCache.markChanged()
        }
    }

    /** Runtime local transform of this scene object; mutations do not trigger persistence or network sync. */
    val localTransform: TrsTransformF get() = localTransformState

    /**
     * Saved/synced local transform of this scene object. Mutating it updates [localTransform] and notifies
     * persistence/sync observers; matching the prefab/model base automatically clears the override.
     */
    val persistedTransform: TrsTransformF get() = getOrCreatePersistedTransform()

    /** Saved/synced local transform override, or `null` when this node matches its prefab/model/identity base. */
    val persistedTransformOrNull: TrsTransformF? get() = getPersistedTransformOrNull()

    /** Clears any saved transform override and restores [localTransform] to this node's prefab/model/identity base. */
    fun resetPersistedTransform() = clearPersistedTransform()

    /** Cached live view; copy it when the matrix must remain unchanged after later scene updates. */
    val worldTransform: Mat4f get() = worldTransformCache.get()

    internal fun markWorldTransformChanged() {
        worldTransformCache.markChanged()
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
        hierarchyChanged(isPersistent)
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

    fun resolveAddress(address: SceneAddress): SceneObject? {
        val ownerId = address.owner
        if (ownerId != null) {
            val externalRoot = scene.context.resolveExternalScene(ownerId)
                ?.takeUnless { it.isRemoved || it.scene.isClosed }
                ?: return null
            return if (address.instanceId == SceneAddress.SELF) {
                externalRoot.resolveRelative(address.importedPath)
            } else {
                externalRoot.scene.resolve(address.local())
            }?.takeUnless { it.isRemoved || it.scene.isClosed }
        }
        return if (address.instanceId == SceneAddress.SELF) enclosingSourceRoot().resolveRelative(address.importedPath)
        else scene.resolve(address)
    }

    /**
     * Resolves [address] (local or cross-scene) and returns the target [SceneObject] alongside its transform
     * expressed in `this.scene`'s coordinate frame (using double-precision origin subtraction across scenes).
     */
    fun resolveAddressInOwnSpace(address: SceneAddress, out: MutableMat4f = MutableMat4f()): Pair<SceneObject, Mat4f>? {
        val target = resolveAddress(address) ?: return null
        if (target.scene === scene) {
            return target to out.set(target.worldTransform)
        }
        val ownSpace = scene.context.worldSpace()
        val otherSpace = target.scene.context.worldSpace()
        ownSpace.matrixFrom(otherSpace, out).mul(target.worldTransform)
        return target to out
    }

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
        worldTransformCache.markChanged()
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
            invalidateVisibleChildren()
            hierarchyChanged(isPersistent)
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
            worldTransformCache.markChanged()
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
            hierarchyChanged(child.isPersistent)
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
        worldTransformCache.markChanged()
        clearBaselines()
        isRemoved = true
        scene.forget(this)
        val listeners = removalListeners
        removalListeners = null
        listeners?.toList()?.forEach { listener -> failures.capture { listener() } }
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
        hierarchyChanged(child.isPersistent)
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
