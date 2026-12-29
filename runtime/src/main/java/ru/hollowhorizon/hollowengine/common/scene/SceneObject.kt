package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import java.util.*

/**
 * Node in a [Scene] hierarchy holding spatial transform, active/visible state, child tree, and components.
 */
class SceneObject internal constructor(
    override val scene: Scene,
    physicalParent: SceneObject?,
    name: String,
    isImported: Boolean = false,
    internal val isSynthetic: Boolean = false,
) : ComponentOwner {
    var isImported: Boolean = isImported
        internal set

    internal var physicalParent: SceneObject? = physicalParent
        private set
    /** Nearest structural boundary. Disabling a component never transfers its children to the world. */
    var scope: SceneScope? = physicalParent?.let { it.childScope ?: it.scope }
        internal set
    internal val childScope: SceneScope? get() = componentState?.childScope
    private var ownChildren: MutableList<SceneObject>? = null
    internal val physicalChildren: List<SceneObject> get() = ownChildren ?: emptyList()

    private var visibleChildren: List<SceneObject>? = null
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

    internal var sourceMount: SceneSourceMount? = null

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

    /**
     * Runtime local switch of this scene object; mutations affect [isActive] without triggering
     * persistence or network sync.
     */
    var enabled: Boolean = true
        set(value) = scene.mutate {
            checkAttached()
            if (field == value) return@mutate
            field = value
            activityChanged(false)
            val failures = SceneFailures()
            refreshActivity(failures)
            failures.throwIfAny()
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
            activityChanged(true)
            if (physicalParent?.isVisible != false) notifyBranchVisibility()
        }
    override var isRemoved: Boolean = false
        private set
    val isolatesChildren: Boolean get() = componentState?.isolatesChildren == true
    val isTemplate: Boolean get() = physicalParent?.let { it.isolatesChildren || it.isTemplate } == true
    private val childrenActive: Boolean get() = isActive && !isolatesChildren
    private val childrenEnabled get() = branchEnabled && componentState?.templateEnabled != false

    internal var branchEnabled: Boolean = physicalParent?.childrenEnabled ?: !scene.isClosed
        private set

    private var activeChanged = false

    override var isActive: Boolean = physicalParent?.childrenActive ?: !scene.isClosed
        get() = !isRemoved && !scene.isClosed && field
        private set

    var sourceProblem: String? = null
        internal set
    val sceneSource: SceneSource? get() = sourceMount?.source
    fun hasSourceCycle(source: SceneSource): Boolean = hasPrefabSourceCycle(source)

    /** Links or clears an external [SceneSource] (`.prefab` or model asset) on this node. */
    fun setSceneSource(source: SceneSource?) {
        require(source?.isModelAsset != true || scene.extensionOrNull<ComponentLoad>() != null ||
            ComponentHierarchy.allowsModelSource(this)) {
            "This branch does not allow model sources"
        }
        if (source != null && scene.extensionOrNull<ComponentLoad>() == null)
            sourceProblem(source)?.let { throw IllegalArgumentException(it) }
        updateSceneSource(source)
    }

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
            worldTransformListeners?.forEach { it() }
            ownChildren?.forEach { it.worldTransformCache.markChanged() }
        }

        fun get(): Mat4f {
            if (scene.hasExternalTransformParent) scene.syncExternalTransformParent()
            if (!dirty) return matrix
            val parentTransform = this@SceneObject.parentTransform
            if (parentTransform == null) matrix.set(localTransform.matrixF)
            else matrix.set(parentTransform).mul(localTransform.matrixF)
            dirty = false
            return matrix
        }
    }

    private val worldTransformCache = WorldTransformCache()
    private var worldTransformListeners: MutableSet<() -> Unit>? = null
    private var poseListeners: MutableSet<() -> Unit>? = null

    /** Includes ancestor and host changes. Read the matrix later, once the new pose is complete. */
    internal fun onWorldTransformInvalidated(listener: () -> Unit): AutoCloseable {
        val listeners = worldTransformListeners ?: linkedSetOf<() -> Unit>().also { worldTransformListeners = it }
        listeners.add(listener)
        return AutoCloseable {
            listeners.remove(listener)
            if (listeners.isEmpty()) worldTransformListeners = null
        }
    }

    /** Includes animation writes, which do not publish authored transform edits. */
    internal fun onLocalPoseChanged(listener: () -> Unit): AutoCloseable {
        val listeners = poseListeners ?: linkedSetOf<() -> Unit>().also { poseListeners = it }
        listeners.add(listener)
        return AutoCloseable {
            listeners.remove(listener)
            if (listeners.isEmpty()) poseListeners = null
        }
    }

    /** Runtime writes invalidate world matrices without publishing scene edits. */
    val localTransform: TrsTransformF = object : TrsTransformF() {
        override fun markDirty() {
            super.markDirty()
            worldTransformCache.markChanged()
            poseListeners?.forEach { it() }
        }
    }

    internal fun unpackDefaults() {
        componentState?.defaults = null
        componentState?.removedDefaults = null
    }

    /** Cached live view; copy it when the matrix must remain unchanged after later scene updates. */
    val worldTransform: Mat4f get() = worldTransformCache.get()

    internal fun markWorldTransformChanged() {
        worldTransformCache.markChanged()
    }

    val address: SceneAddress
        get() {
            checkAttached()
            val segments = ArrayList<String>()
            var current: SceneObject? = this
            while (current != null) {
                if (!current.isSynthetic) segments.add(current.name)
                current = current.physicalParent
            }
            return SceneAddress(segments.asReversed())
        }

    fun child(name: String): SceneObject? = children.firstOrNull { it.name == name }

    fun resolveRelative(path: List<String>): SceneObject? {
        var current: SceneObject = this
        for (segment in path) current = current.child(segment) ?: return null
        return current
    }

    fun rename(value: String) = scene.mutate {
        checkAttached()
        if (name == value) return@mutate
        val siblings = parent?.children ?: scene.children
        requireUniqueName(siblings, value, this)
        name = value
        hierarchyChanged(true)
    }

    fun create(name: String): SceneObject = scene.mutate {
        checkAttached()
        if (scene.extensionOrNull<ComponentLoad>() == null) {
            ComponentHierarchy.childProblem(this)?.let { throw IllegalArgumentException(it) }
        }
        requireUniqueName(children, name)
        scene.createObject(this, name, imported = false).also(::addChild)
    }

    fun importChild(name: String): SceneObject = scene.mutate {
        checkAttached()
        val logical = if (isSynthetic) checkNotNull(parent) else this
        if (scene.extensionOrNull<ComponentLoad>() == null) {
            ComponentHierarchy.childProblem(logical)?.let { throw IllegalArgumentException(it) }
        }
        requireUniqueName(logical.children, name)
        scene.createObject(this, name, imported = true).also(::addChild)
    }

    private fun notifyBranchVisibility() {
        notifyObserverActivity()
        ownChildren?.forEach { it.notifyBranchVisibility() }
    }

    /** Moves an authored child to another node in the same scene, keeping the child's local pose. */
    fun reparent(newParent: SceneObject) = scene.mutate {
        checkAttached()
        newParent.checkAttached()
        require(!isImported && parent != null) { "Only authored children can be moved" }
        require(newParent.scene === scene && !newParent.isSynthetic) { "Invalid scene parent" }
        if (parent === newParent) return@mutate
        var ancestor: SceneObject? = newParent
        while (ancestor != null) {
            require(ancestor !== this) { "Cannot move a node below itself" }
            ancestor = ancestor.parent
        }
        requireUniqueName(newParent.children, name)
        if (scene.extensionOrNull<ComponentLoad>() == null) {
            ComponentHierarchy.placementProblem(this, newParent)?.let { throw IllegalArgumentException(it) }
        }
        val previousRoot = placementRoot()
        checkNotNull(physicalParent).forgetChild(this)
        physicalParent = newParent
        parent = newParent
        val failures = SceneFailures()
        val inherited = newParent.childScope ?: newParent.scope
        val scopeChanged = scope !== inherited
        inheritScope(inherited, failures)
        scene.extensionOrNull<SceneWorldState>()?.moved(this, previousRoot)
        newParent.addChild(this)
        worldTransformCache.markChanged()
        refreshActivity(failures)
        if (scene.context.runsLifecycles || scopeChanged) refreshComponentScope(failures)
        failures.throwIfAny()
    }

    fun remove() = scene.mutate {
        if (!isRemoved) {
            val failures = SceneFailures()
            removeInternal(failures)
            failures.throwIfAny()
        }
    }

    fun resolveAddress(address: SceneAddress): SceneObject? = resolveOwner(address) as? SceneObject

    /**
     * Resolves [address] (local or cross-scene) and returns the target [SceneObject] alongside its transform
     * expressed in `this.scene`'s coordinate frame (using double-precision origin subtraction across scenes).
     */
    fun resolveAddressInOwnSpace(address: SceneAddress, out: MutableMat4f = MutableMat4f()): Pair<SceneObject, Mat4f>? {
        val target = resolveAddress(address) ?: return null
        if (!sharesSpaceWith(target)) return null
        if (target.scene === scene) {
            return target to out.set(target.worldTransform)
        }
        val ownSpace = scene.context.worldSpace()
        val otherSpace = target.scene.context.worldSpace()
        ownSpace.matrixFrom(otherSpace, out).mul(target.worldTransform)
        return target to out
    }

    /** Builds a relative address from `this` root down to [target], or null if outside this subtree. */
    fun selfAddressOf(target: SceneObject): SceneAddress? {
        if (target === this) return SceneAddress.self()
        val segments = ArrayList<String>()
        var current: SceneObject? = target
        while (current != null && current !== this) {
            if (!current.isSynthetic) segments += current.name
            current = current.physicalParent
        }
        return if (current === this) SceneAddress.self(segments.asReversed()) else null
    }

    /** Builds a [SceneAddress] from this node's enclosing source scope to [target], falling back to [target]'s address. */
    fun targetAddressOf(target: SceneObject): SceneAddress =
        enclosingSourceRoot().selfAddressOf(target) ?: target.address

    override fun attach(value: Any, id: UUID, enabled: Boolean): UUID =
        componentSet.add(value, id, enabled).also { clearRemovedDefaultOnAttach(id) }

    override fun attachLocal(value: Any, id: UUID, enabled: Boolean): UUID =
        componentSet.add(value, id, enabled, local = true)

    override fun setComponent(id: UUID, value: Any) = componentSet.set(id, value)
    override fun componentEnabled(id: UUID): Boolean = componentState?.enabled(id) == true
    override fun setComponentEnabled(id: UUID, enabled: Boolean) =
        componentSet.setEnabled(id, enabled)
    override fun detach(id: UUID): Boolean {
        if (scene.extensionOrNull<ComponentLoad>() == null && ComponentHierarchy.removalProblem(this, id) != null) return false
        return detachInternal(id, recordDefaultRemoval = true)
    }

    internal fun restoreUnknown(value: Any, id: UUID) = componentSet.restoreUnknown(value, id)
    internal fun unknownComponents(): Map<UUID, Any> = componentState?.unknownComponents() ?: emptyMap()
    override fun isLocal(id: UUID) = componentState?.isLocal(id) == true
    internal fun removeComponentInMutation(id: UUID, failures: SceneFailures) {
        componentState?.removeInMutation(id, failures)
    }

    /** Detaches every `@LooseOnDeath` component on this node and its descendants. */
    internal fun stripLooseOnDeath() {
        fun removeLoose(owner: ComponentOwner) {
            for ((id, value) in owner.components.entries.toList()) {
                if (ComponentRegistry.isLooseOnDeath(value)) owner.detach(id)
            }
        }
        if (parent == null) removeLoose(scene)
        removeLoose(this)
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

    /** Preserve imported objects and reuse matching children in the order supplied by the source. */
    internal fun reconcileChildren(names: Set<String>, visit: (SceneObject) -> Unit) {
        for (child in children.toList()) {
            if (child.isImported) visit(child)
            else if (child.name !in names) child.remove()
        }
        val ordered = names.map { name ->
            val child = child(name) ?: create(name)
            require(!child.isImported) { "Node '$name' conflicts with an imported child" }
            visit(child)
            child
        }
        orderReconciledChildren(ordered)
    }

    private fun orderReconciledChildren(ordered: List<SceneObject>) {
        val children = ownChildren ?: return
        if (ordered.size < 2) return
        var next = 0
        var changed = false
        for (index in children.indices) {
            val child = children[index]
            if (child.isImported) continue
            val expected = ordered[next++]
            if (child !== expected) {
                children[index] = expected
                changed = true
            }
        }
        if (changed) {
            invalidateVisibleChildren()
            hierarchyChanged(true)
        }
    }

    internal fun moveWithinLogicalParent(newParent: SceneObject) = scene.mutate {
        checkAttached()
        newParent.checkAttached()
        require(newParent.scene === scene) { "Cannot move a node between scenes" }
        require(isImported && !isSynthetic) { "Only authored imported nodes can be moved" }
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
        scene.createObject(this, name, imported = true, synthetic = true).also(::addChild)
    }

    /** Restore the original draw order without remounting siblings. */
    internal fun restoreSiblingIndex(index: Int) = scene.mutate {
        checkAttached()
        val owner = checkNotNull(physicalParent)
        val siblings = checkNotNull(owner.ownChildren)
        val from = siblings.indexOf(this)
        val to = index.coerceIn(siblings.indices)
        if (from != to) {
            siblings.add(to, siblings.removeAt(from))
            owner.invalidateVisibleChildren()
            owner.hierarchyChanged(true)
        }
    }

    internal fun forgetChild(child: SceneObject) {
        val children = ownChildren ?: return
        if (children.remove(child)) {
            if (children.isEmpty()) ownChildren = null
            hierarchyChanged(!child.isImported)
            invalidateVisibleChildren()
        }
    }


    internal fun removeInternal(failures: SceneFailures) {
        if (isRemoved) return
        ownChildren?.toList()?.asReversed()?.forEach { it.removeInternal(failures) }
        componentState?.finish(failures)
        scene.extensionOrNull<SceneConstraintState>()?.returnPoses?.remove(this)
        failures.capture { observer?.onRemoved() }
        observer = null
        worldTransformCache.markChanged()
        if (!scene.isClosed) {
            for ((owner, id) in sourceMount?.defaults.orEmpty()) {
                if (owner === scene) scene.removeDefaultComponent(id, failures)
            }
        }
        sourceMount = null
        isRemoved = true
        poseListeners = null
        worldTransformListeners = null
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
        hierarchyChanged(!child.isImported)
        invalidateVisibleChildren()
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
        val active = !isRemoved && !scene.isClosed && enabled && (physicalParent?.childrenActive ?: true)
        val branch = !isRemoved && !scene.isClosed && enabled && (physicalParent?.childrenEnabled ?: true)
        if (isActive == active && branchEnabled == branch) return
        branchEnabled = branch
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
