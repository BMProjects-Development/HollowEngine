package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.models.ModelNodeSource
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import java.util.*

private val EMPTY_WEIGHTS = FloatArray(0)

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

    internal fun dependsOn(dependency: ResourceLocation): Boolean =
        dependency in resolvedDependencies || sceneSource?.location?.let(ScenePrefabs::parse) == dependency

    fun hasSourceCycle(source: SceneSource): Boolean {
        val parsed = ScenePrefabs.parse(source.location) ?: return false
        var current: SceneObject? = this
        while (current != null) {
            if (parsed in current.resolvedDependencies ||
                current.sceneSource?.location?.let(ScenePrefabs::parse) == parsed
            ) return true
            current = current.physicalParent
        }
        return false
    }

    internal data class DefaultComponent(val value: Any, val enabled: Boolean)

    var sceneSource: SceneSource? = sceneSource
        private set
    internal var resolvedDependencies: Set<ResourceLocation> = emptySet()

    internal var unresolvedOverrides: ListTag? = null
    internal var pendingSourceOps: List<PrefabOp>? = null
    internal var customSourceReloader: (() -> Unit)? = null
    internal var deferredSyncOnly = false
    internal var sourceReady = false
    internal var sourceImportedChildren: MutableSet<SceneObject>? = null
    internal var sourceDefaultComponents: MutableSet<UUID>? = null
    internal var enclosingImportedChildren: MutableSet<SceneObject>? = null
    internal var enclosingDefaultComponents: MutableSet<UUID>? = null
    internal var sourceManagedSources = false
    internal var hasMountedModel = false
    internal var defaultComponents: MutableMap<UUID, DefaultComponent>? = null
    internal var removedDefaults: MutableSet<UUID>? = null
    internal var physicalParent: SceneObject? = physicalParent
        private set
    private var ownChildren: MutableList<SceneObject>? = null
    internal val physicalChildren: List<SceneObject> get() = ownChildren ?: emptyList()
    internal var childrenRevision: Int = 0
        private set
    internal var branchRevision: Int = 0
        private set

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

    private var visibleChildren: List<SceneObject>? = null
    private var childIndex: ChildIndex? = null
    private var componentState: SceneComponentStore? = null
    internal var observer: SceneObjectObserver? = null
        private set
    private val componentSet: SceneComponentStore
        get() = componentState ?: SceneComponentStore(this).also { componentState = it }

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
    private var occurrence: Int = occurrence
    val importedOccurrence: Int? get() = if (createdId == null) occurrence else null
    internal var defaultEnabled: Boolean = true
        private set
    private var persistedEnabled: Boolean? = null
    internal val persistedNodeEnabled: Boolean get() = persistedEnabled ?: enabled
    var enabled: Boolean = true
        private set
    override var isRemoved: Boolean = false
        private set
    val isolatesChildren: Boolean get() = componentState?.isolatesChildren == true
    val isTemplate: Boolean get() = physicalParent?.let { it.isolatesChildren || it.isTemplate } == true
    val enabledInHierarchy: Boolean get() = !isRemoved && !scene.isClosed && enabled && (physicalParent?.enabledInHierarchy != false)
    private val childrenActive: Boolean get() = isActive && !isolatesChildren
    private var effectiveActive = physicalParent?.childrenActive ?: !scene.isClosed
    private var activeChanged = false
    override val isActive: Boolean get() = !isRemoved && !scene.isClosed && effectiveActive

    private var modelState: ModelState? = null
    internal var defaultRestTransform: TrsTransformF? = null
        private set
    internal var importedRestTransform: TrsTransformF? = null
        private set
    val modelSource: ModelNodeSource? get() = modelState?.source
    val source: ModelNodeSource get() = checkNotNull(modelSource) { "Scene object '$name' has no model source" }
    val poseIndex: Int get() = source.index
    val poseName: String get() = source.name ?: "Node_$poseIndex"
    val poseParent: SceneObject? get() = physicalParent?.takeIf { it.modelState != null }
    val restTransform: TrsTransformF get() = importedRestTransform ?: defaultRestTransform ?: source.restTransform
    val acceptsPose: Boolean
        get() {
            val state = modelState ?: return false
            if (!isActive) return false
            if (!isSynthetic || state.hasGeometry) return true
            return children.isEmpty() || children.any { it.isActive }
        }
    var isAnimated: Boolean
        get() = modelState?.isAnimated == true
        set(value) {
            checkNotNull(modelState).isAnimated = value
        }
    val baseMorphWeights: FloatArray get() = modelState?.baseWeights ?: EMPTY_WEIGHTS
    val morphWeights: FloatArray get() = modelState?.weights ?: EMPTY_WEIGHTS
    internal val modelVisible: Boolean get() = modelState?.visible ?: (physicalParent?.modelVisible != false)

    internal fun setModelSource(source: ModelNodeSource, weights: FloatArray? = null) {
        checkAttached()
        require(source.restTransform !== localTransform) { "The rest transform must not alias the scene object's pose" }
        modelState = ModelState(source, weights)
        (importedRestTransform ?: defaultRestTransform)?.let(localTransform::set)
    }

    internal fun clearModelSource() {
        modelState = null
    }

    internal fun setDefaultRestTransform(transform: TrsTransformF?) {
        checkAttached()
        require(createdId == null && !isSynthetic) { "Default rest overrides require an imported scene object" }
        defaultRestTransform = transform?.let { TrsTransformF().set(it) }
        if (importedRestTransform == null) {
            val effective = defaultRestTransform ?: modelSource?.restTransform
            if (effective != null) localTransform.set(effective) else localTransform.setIdentity()
        }
        markBranchChanged()
    }

    /** Overrides the rest pose of an imported node in this instance. */
    fun setImportedRestTransform(transform: TrsTransformF?) = scene.mutate {
        checkAttached()
        require(createdId == null && !isSynthetic) { "Rest overrides require an imported scene object" }
        importedRestTransform = transform?.let { TrsTransformF().set(it) }
        val effective = importedRestTransform ?: defaultRestTransform ?: modelSource?.restTransform
        if (effective != null) localTransform.set(effective) else localTransform.setIdentity()
        markBranchChanged()
    }

    internal fun includeSyntheticGeometry() {
        checkNotNull(modelState).hasGeometry = true
    }

    internal fun setModelVisibility(visible: Boolean, includeChildren: Boolean = true) {
        val state = modelState ?: return
        if (state.visible != visible) {
            state.visible = visible
            markBranchChanged()
            observer?.onActivityChanged(isActive)
        }
        if (includeChildren) ownChildren?.forEach { it.setModelVisibility(visible) }
    }

    fun resetPose() {
        val state = modelState ?: return
        if (acceptsPose) state.reset(localTransform, restTransform)
    }

    private class ModelState(val source: ModelNodeSource, initialWeights: FloatArray?) {
        val baseWeights = initialWeights?.takeIf { it.isNotEmpty() }?.copyOf() ?: EMPTY_WEIGHTS
        val weights = if (baseWeights.isEmpty()) EMPTY_WEIGHTS else baseWeights.copyOf()
        var hasGeometry = false
        var visible = true
        var isAnimated = false
        private var resetVersion = -1
        private var restVersion = -1

        fun reset(current: TrsTransformF, rest: TrsTransformF) {
            isAnimated = false
            if (current.modCount != resetVersion || rest.modCount != restVersion) {
                if (current.translation != rest.translation || current.rotation != rest.rotation || current.scale != rest.scale) {
                    current.set(rest)
                }
                resetVersion = current.modCount
                restVersion = rest.modCount
            }
            if (weights.isNotEmpty()) baseWeights.copyInto(weights)
        }
    }

    private var cachedWorldTransform: MutableMat4f? = null
    private var worldTransformDirty = true
    private var cachedWorldVersion = 0
    private var inheritedVersion = 0
    private var hasInheritedVersion = false

    /** Changes when the cached world matrix is recomputed. */
    internal val worldVersion: Int
        get() {
            worldTransform
            return cachedWorldVersion
        }

    private var persistedLocalTransform: TrsTransformF? = null
    private var suppressingPoseRevision = false
    internal val persistedPose: TrsTransformF get() = persistedLocalTransform ?: localTransform

    /** Use transform methods or call markDirty() after changing its mutable vectors directly. */
    val localTransform: TrsTransformF = object : TrsTransformF() {
        override fun markDirty() {
            super.markDirty()
            worldTransformDirty = true
            if (modelState == null && !suppressingPoseRevision && isPersistent) {
                persistedLocalTransform = null
                markBranchChanged()
            }
        }
    }

    internal fun setLocalTransform(value: TrsTransformF, persist: Boolean = true) {
        if (persist) {
            val saved = persistedLocalTransform
            val persistedChanged = saved == null || !saved.hasSamePoseAs(value)
            persistedLocalTransform = null
            if (!localTransform.hasSamePoseAs(value)) {
                if (persistedChanged) {
                    localTransform.set(value)
                } else {
                    suppressingPoseRevision = true
                    try {
                        localTransform.set(value)
                    } finally {
                        suppressingPoseRevision = false
                    }
                }
            } else if (saved != null && persistedChanged) {
                markBranchChanged(bumpSceneRevision = true)
            }
            return
        }
        if (isPersistent && modelState == null) {
            if (persistedLocalTransform == null) persistedLocalTransform = TrsTransformF().set(localTransform)
            if (value.hasSamePoseAs(persistedLocalTransform)) persistedLocalTransform = null
        }
        if (localTransform.hasSamePoseAs(value)) return
        suppressingPoseRevision = true
        try {
            localTransform.set(value)
        } finally {
            suppressingPoseRevision = false
        }
    }

    internal fun restorePersistedTransform() {
        val saved = persistedLocalTransform ?: return
        setLocalTransform(saved, persist = false)
    }

    internal fun restorePersistedEnabled() {
        val saved = persistedEnabled ?: return
        setEnabled(saved, persist = false)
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
                ownChildren?.forEach { it.worldTransformDirty = true }
            }
            return result
        }

    val address: SceneAddress
        get() {
            checkAttached()
            val segments = mutableListOf<ScenePathSegment>()
            var current = this
            while (current.createdId == null) {
                if (!current.isSynthetic) segments.add(ScenePathSegment(current.name, current.occurrence))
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
        occurrence = 1
        index?.add(this)
        markBranchChanged(bumpSceneRevision = isPersistent)
    }

    fun create(name: String, id: UUID = UUID.randomUUID(), persistent: Boolean = true): SceneObject = scene.mutate {
        checkAttached()
        require(!persistent || isPersistent) { "Cannot create a persistent child under a non-persistent node" }
        requireUniqueName(children.filter { it.isPersistent == persistent }, name)
        scene.createObject(this, name, id, persistent = persistent).also(::addChild)
    }

    internal fun setMountSource(source: SceneSource?) {
        sceneSource = source
    }

    /** Links or clears an external [SceneSource] (`.prefab` or model asset) on this node. */
    fun setSceneSource(source: SceneSource?) = scene.mutate {
        checkAttached()
        require(!isSynthetic) { "Cannot assign a scene source to a synthetic node" }
        if (sceneSource == source) return@mutate
        val failures = SceneFailures()
        clearPrefabSourceContents(failures)
        failures.throwIfAny()
        sceneSource = source
        if (source == null) pendingSourceOps = null
        resolvedDependencies = emptySet()
        sourceReady = false
        markBranchChanged()
        if (source != null && scene.context.runsLifecycles) {
            scene.defer {
                if (!isRemoved && !scene.isClosed && sceneSource == source) {
                    mountSceneSource()
                }
            }
        }
    }

    /** Reloads the currently linked [sceneSource] from disk/registry while retaining local overrides. */
    fun reloadSceneSource() {
        checkAttached()
        if (sceneSource == null && customSourceReloader == null) return
        customSourceReloader?.let { reloader ->
            reloader()
            return
        }
        if (scene.context.runsLifecycles) {
            mountSceneSource()
        }
    }

    /** Breaks the link to [sceneSource], promoting all imported children and default components into regular authored data. */
    fun unpackSceneSource() = scene.mutate {
        checkAttached()
        if (sceneSource == null) return@mutate
        sceneSource = null
        resolvedDependencies = emptySet()
        sourceReady = false
        sourceImportedChildren = null
        sourceDefaultComponents = null
        enclosingImportedChildren = null
        enclosingDefaultComponents = null
        sourceManagedSources = false
        unresolvedOverrides = null
        pendingSourceOps = null
        customSourceReloader = null
        defaultComponents = null
        removedDefaults = null
        promoteImportedDescendants()
        markBranchChanged()
    }

    internal fun mountSceneSource() {
        if (isRemoved || scene.isClosed) return
        val current = sceneSource ?: return
        val targetId = ScenePrefabs.parse(current.location) ?: return
        val evaluated = ScenePrefabs.evaluate(targetId, collectAncestorDependencies(), scene.context.side) ?: return
        if (sourceReady) SceneTreeData.retainSourceOverrides(this)
        PrefabEvaluator.mount(this, evaluated)
    }

    private fun collectAncestorDependencies(): Set<ResourceLocation> {
        val ancestors = LinkedHashSet<ResourceLocation>()
        var current = physicalParent
        while (current != null) {
            current.sceneSource?.location?.let(ScenePrefabs::parse)?.let(ancestors::add)
            ancestors.addAll(current.resolvedDependencies)
            current = current.physicalParent
        }
        return ancestors
    }

    internal fun enclosingSourceRoot(): SceneObject {
        var current: SceneObject = this
        while (true) {
            if (current.sceneSource != null || current.hasMountedModel) return current
            val parent = current.physicalParent ?: return current
            current = parent
        }
    }

    internal fun enclosingSourceReady(): Boolean {
        var current: SceneObject? = this
        while (current != null) {
            if (current.sceneSource != null || current.hasMountedModel) return current.sourceReady
            current = current.physicalParent
        }
        return false
    }

    internal fun resolveChild(segment: ScenePathSegment): SceneObject? =
        importedChild(segment)
            ?: children.firstOrNull { it.isPersistent && it.createdId != null && it.name == segment.name && segment.occurrence == 1 }
            ?: children.firstOrNull { !it.isPersistent && it.createdId != null && it.name == segment.name && segment.occurrence == 1 }

    internal fun resolveRelative(path: List<ScenePathSegment>): SceneObject? {
        var current: SceneObject = this
        for (segment in path) {
            current = current.resolveChild(segment) ?: return null
        }
        return current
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
            if (!current.isSynthetic) {
                segments += ScenePathSegment(current.name, current.importedOccurrence ?: 1)
            }
            current = current.physicalParent
        }
        if (current !== this) return null
        return SceneAddress(SceneAddress.SELF, segments.asReversed())
    }

    /** Builds a [SceneAddress] from this node's enclosing source scope to [target], falling back to [target]'s address. */
    fun targetAddressOf(target: SceneObject): SceneAddress =
        enclosingSourceRoot().selfAddressOf(target) ?: target.address

    private fun clearPrefabSourceContents(failures: SceneFailures) {
        sourceImportedChildren?.toList()?.forEach { child ->
            if (!child.isRemoved) child.removeInternal(failures)
        }
        sourceImportedChildren = null
        sourceDefaultComponents?.toList()?.forEach { oldId ->
            removeDefaultComponentInMutation(oldId, failures)
        }
        sourceDefaultComponents = null
    }

    private fun removeDefaultComponentInMutation(id: UUID, failures: SceneFailures) {
        val previousDefault = defaultComponents?.remove(id)
        if (defaultComponents?.isEmpty() == true) defaultComponents = null
        removedDefaults?.let { removed ->
            if (removed.remove(id) && removed.isEmpty()) removedDefaults = null
        }
        val current = if (isPersistent) persistedComponent(id) else component(id)
        val currentEnabled = if (isPersistent) persistedComponentEnabled(id) else componentEnabled(id)
        if (previousDefault != null && current == previousDefault.value && currentEnabled == previousDefault.enabled) {
            componentState?.removeInMutation(id, failures)
        }
    }

    internal fun setDefaultEnabled(value: Boolean) {
        val previous = defaultEnabled
        if (previous == value) return
        defaultEnabled = value
        if (enabled == previous) setEnabled(value)
    }

    private fun promoteImportedDescendants() {
        for (child in physicalChildren.toList()) {
            if (child.isSynthetic || !child.isPersistent) continue
            if (child.createdId == null) {
                val id = UUID.randomUUID()
                val oldSegment = ScenePathSegment(child.name, child.occurrence)
                val targetName = uniqueAuthoredName(child.name)
                child.createdId = id
                child.name = targetName
                child.occurrence = 1
                (child.importedRestTransform ?: child.defaultRestTransform)?.let {
                    child.localTransform.set(it)
                }
                child.importedRestTransform = null
                child.defaultRestTransform = null
                child.defaultEnabled = true
                child.defaultComponents = null
                child.removedDefaults = null
                child.sourceImportedChildren = null
                child.sourceDefaultComponents = null
                child.enclosingImportedChildren = null
                child.enclosingDefaultComponents = null
                child.sourceManagedSources = false
                child.unresolvedOverrides = null
                if (child.sceneSource == null) child.pendingSourceOps = null
                scene.registerAuthored(child, id)
                logicalOwner()?.childIndex?.promote(oldSegment, child)
            }
            child.promoteImportedDescendants()
        }
    }

    private fun uniqueAuthoredName(preferred: String): String {
        val existing = children.filter { it.createdId != null && it.isPersistent }.mapTo(HashSet()) { it.name }
        if (preferred !in existing) return preferred
        var index = 2
        while ("$preferred ($index)" in existing) index++
        return "$preferred ($index)"
    }

    fun importChild(name: String): SceneObject = scene.mutate {
        checkAttached()
        require(name.isNotBlank()) { "Scene object name cannot be blank" }
        val siblings = children
        require(siblings.none { it.isPersistent == isPersistent && it.createdId != null && it.name == name }) {
            "Duplicate sibling name: $name"
        }
        val occurrence =
            (siblings.asSequence().filter { it.createdId == null && it.name == name }.maxOfOrNull { it.occurrence }
                ?: 0) + 1
        scene.createObject(this, name, null, occurrence, persistent = isPersistent).also(::addChild)
    }

    fun setEnabled(value: Boolean, persist: Boolean = true) = scene.mutate {
        checkAttached()
        val bumpSceneRevision: Boolean
        if (!isPersistent) {
            if (enabled == value) return@mutate
            bumpSceneRevision = false
        } else if (persist) {
            val hadOverride = persistedEnabled != null
            val persistedChanged = !hadOverride || persistedEnabled != value
            persistedEnabled = null
            if (enabled == value) {
                if (hadOverride && persistedChanged) markBranchChanged(bumpSceneRevision = true)
                return@mutate
            }
            bumpSceneRevision = persistedChanged
        } else {
            if (persistedEnabled == null) persistedEnabled = enabled
            if (value == persistedEnabled) persistedEnabled = null
            if (enabled == value) return@mutate
            bumpSceneRevision = false
        }
        enabled = value
        if (persist || !isPersistent) markBranchChanged(bumpSceneRevision = bumpSceneRevision)
        val failures = SceneFailures()
        updateBranchActivity()
        notifyBranchActivity(failures)
        failures.throwIfAny()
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

    // Snapshot reconciliation validates the destination tree before changing any parent links.
    internal fun unlinkForReconciliation() {
        checkNotNull(physicalParent).forgetChild(this)
    }

    internal fun linkReconciled(newParent: SceneObject, newName: String) {
        name = newName
        physicalParent = newParent
        parent = newParent
        newParent.addChild(this)
        worldTransformDirty = true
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

    internal fun refreshActivity(failures: SceneFailures) {
        updateBranchActivity()
        notifyBranchActivity(failures)
    }

    override fun attach(
        value: Any,
        id: UUID,
        enabled: Boolean,
        persistent: Boolean,
    ): UUID = componentSet.add(value, id, enabled, persistent).also {
        if (persistent) {
            removedDefaults?.let { removed ->
                if (removed.remove(id) && removed.isEmpty()) removedDefaults = null
            }
        }
    }

    internal fun restoreUnknown(value: Any, id: UUID) = componentSet.restoreUnknown(value, id)
    internal fun unknownComponents(): Map<UUID, Any> = componentState?.unknownComponents() ?: emptyMap()
    internal fun isComponentPersistent(id: UUID): Boolean = componentSet.isPersistent(id)
    internal fun persistedComponent(id: UUID): Any? = componentSet.persistedComponent(id)
    internal fun persistedComponentEnabled(id: UUID): Boolean = componentSet.persistedComponentEnabled(id)
    internal fun persistedComponents(): Map<UUID, Any> = componentSet.persistedComponents()
    override fun setComponent(id: UUID, value: Any, persist: Boolean) = componentSet.set(id, value, persist)
    override fun componentEnabled(id: UUID): Boolean = componentState?.enabled(id) == true
    internal fun componentLifecycle(id: UUID): ComponentLifecycle? = componentState?.lifecycle(id)
    override fun setComponentEnabled(id: UUID, enabled: Boolean, persist: Boolean) =
        componentSet.setEnabled(id, enabled, persist)
    override fun detach(id: UUID): Boolean = detachInternal(id, recordDefaultRemoval = true)

    internal fun detachInternal(id: UUID, recordDefaultRemoval: Boolean): Boolean {
        val wasPersistent = isComponentPersistent(id)
        if (componentState?.remove(id) != true) return false
        if (recordDefaultRemoval && wasPersistent && defaultComponents?.containsKey(id) == true) {
            val removed = removedDefaults ?: LinkedHashSet<UUID>().also { removedDefaults = it }
            if (removed.add(id)) markBranchChanged()
        }
        return true
    }

    /** Detaches every `@LooseOnDeath` component on this node and its descendants. */
    internal fun stripLooseOnDeath() {
        for ((id, value) in components.entries.toList()) {
            if (ComponentDescriptorRegistry.isLooseOnDeath(value)) detach(id)
        }
        ownChildren?.toList()?.forEach { it.stripLooseOnDeath() }
    }

    internal fun defaultComponentEntry(id: UUID): DefaultComponent? = defaultComponents?.get(id)

    internal fun isUnchangedDefault(id: UUID, value: Any): Boolean {
        val default = defaultComponents?.get(id) ?: return false
        return default.value == value && persistedComponentEnabled(id) == default.enabled
    }

    internal fun setDefaultComponent(id: UUID, value: Any, enabled: Boolean = true) {
        val defaults = defaultComponents ?: LinkedHashMap<UUID, DefaultComponent>().also { defaultComponents = it }
        val baseline = if (value is Updatable<*>) value.trySnapshot() else value
        val nextDefault = DefaultComponent(baseline, enabled)
        val previousDefault = defaults.put(id, nextDefault)
        if (removedDefaults?.contains(id) == true) return
        val current = if (isPersistent) persistedComponent(id) else component(id)
        val currentEnabled = current != null && if (isPersistent) persistedComponentEnabled(id) else componentEnabled(id)
        if (current == null) {
            if (previousDefault == null && component(id) == null) {
                attach(if (value is Updatable<*>) value.trySnapshot() else value, id, enabled, persistent = isPersistent)
            }
        } else if (previousDefault != null && current == previousDefault.value && currentEnabled == previousDefault.enabled) {
            if (current != value || currentEnabled != enabled) {
                val fresh = if (value is Updatable<*>) value.trySnapshot() else value
                if (current::class == value::class) {
                    if (current != fresh) setComponent(id, fresh, persist = isPersistent)
                    if (currentEnabled != enabled) setComponentEnabled(id, enabled, persist = isPersistent)
                } else {
                    detachInternal(id, recordDefaultRemoval = false)
                    attach(fresh, id, enabled, persistent = isPersistent)
                }
            }
        }
    }

    internal fun removeDefaultComponent(id: UUID) {
        val previousDefault = defaultComponents?.remove(id)
        if (defaultComponents?.isEmpty() == true) defaultComponents = null
        removedDefaults?.let { removed ->
            if (removed.remove(id) && removed.isEmpty()) removedDefaults = null
        }
        val current = if (isPersistent) persistedComponent(id) else component(id)
        val currentEnabled = if (isPersistent) persistedComponentEnabled(id) else componentEnabled(id)
        if (previousDefault != null && current == previousDefault.value && currentEnabled == previousDefault.enabled) {
            detachInternal(id, recordDefaultRemoval = false)
        }
    }

    internal fun applyRemovedDefaults(ids: Set<UUID>, isSynced: (UUID) -> Boolean) {
        val current = removedDefaults
        val next = LinkedHashSet<UUID>()
        if (current != null) {
            for (id in current) {
                if (id !in ids && !isSynced(id)) next.add(id)
            }
        }
        next.addAll(ids)
        val changed = current.orEmpty() != next
        removedDefaults = next.takeIf { it.isNotEmpty() }
        for (id in ids) detachInternal(id, recordDefaultRemoval = false)
        if (changed) markBranchChanged()
    }

    internal fun observe(value: SceneObjectObserver) {
        checkAttached()
        check(observer == null) { "Scene object already has a runtime binding" }
        observer = value
    }

    internal fun unobserve(value: SceneObjectObserver) {
        if (observer === value) observer = null
    }


    fun remove() = scene.mutate {
        if (!isRemoved) {
            val failures = SceneFailures()
            removeInternal(failures)
            failures.throwIfAny()
        }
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

    internal fun importedChild(segment: ScenePathSegment): SceneObject? =
        if (ownChildren.isNullOrEmpty()) null else index().imported[segment]

    /** Moves an imported node across transparent transforms without changing its authored address. */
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
            worldTransformDirty = true
            val failures = SceneFailures()
            updateBranchActivity()
            notifyBranchActivity(failures)
            failures.throwIfAny()
        }
    }

    internal fun importSynthetic(name: String): SceneObject = scene.mutate {
        checkAttached()
        scene.createObject(this, name, null, synthetic = true, persistent = isPersistent).also(::addChild)
    }

    internal fun importModelChild(segment: ScenePathSegment): SceneObject = scene.mutate {
        checkAttached()
        val logicalParent = if (isSynthetic) checkNotNull(parent) else this
        val index = logicalParent.index()
        require(segment !in index.imported) { "Duplicate imported path segment: $segment" }
        require(segment.name !in index.createdNames) {
            "Duplicate sibling name: ${segment.name}"
        }
        scene.createObject(this, segment.name, null, segment.occurrence, persistent = isPersistent).also(::addChild)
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

    private fun index(): ChildIndex = childIndex ?: ChildIndex(isPersistent).also { index ->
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

    internal fun removeInternal(failures: SceneFailures) {
        if (isRemoved) return
        ownChildren?.toList()?.asReversed()?.forEach { it.removeInternal(failures) }
        componentState?.finish(failures)
        failures.capture { observer?.onRemoved() }
        observer = null
        persistedEnabled = null
        persistedLocalTransform = null
        isRemoved = true
        scene.forget(this)
    }

    private fun updateBranchActivity() {
        val active = !isRemoved && !scene.isClosed && enabled && (physicalParent?.childrenActive ?: true)
        if (effectiveActive == active) return
        effectiveActive = active
        activeChanged = true
        ownChildren?.forEach { it.updateBranchActivity() }
    }

    internal fun refreshChildrenActivity(failures: SceneFailures) {
        ownChildren?.forEach { it.updateBranchActivity() }
        if (childrenActive) ownChildren?.forEach { it.notifyBranchActivity(failures) }
        else ownChildren?.asReversed()?.forEach { it.notifyBranchActivity(failures) }
    }

    private fun notifyBranchActivity(failures: SceneFailures) {
        if (!activeChanged) return
        activeChanged = false
        if (effectiveActive) {
            componentState?.refresh(failures, true)
            failures.capture { observer?.onActivityChanged(true) }
            ownChildren?.forEach { it.notifyBranchActivity(failures) }
        } else {
            ownChildren?.asReversed()?.forEach { it.notifyBranchActivity(failures) }
            failures.capture { observer?.onActivityChanged(false) }
            componentState?.refresh(failures, false)
        }
    }

    private fun checkAttached() = check(!isRemoved && !scene.isClosed) { "Scene object has been removed" }

    private class ChildIndex(private val persistent: Boolean) {
        val imported = HashMap<ScenePathSegment, SceneObject>()
        val createdNames = HashSet<String>()

        fun add(child: SceneObject) {
            if (child.isPersistent != persistent) return
            if (child.createdId == null) imported[ScenePathSegment(child.name, child.occurrence)] = child
            else createdNames.add(child.name)
        }

        fun remove(child: SceneObject) {
            if (child.isPersistent != persistent) return
            if (child.createdId == null) imported.remove(ScenePathSegment(child.name, child.occurrence))
            else createdNames.remove(child.name)
        }

        fun promote(oldSegment: ScenePathSegment, child: SceneObject) {
            imported.remove(oldSegment)
            if (child.isPersistent == persistent) createdNames.add(child.name)
        }
    }
}
