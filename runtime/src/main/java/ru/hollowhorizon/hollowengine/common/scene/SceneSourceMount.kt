package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import java.util.UUID

/**
 * Mount-root state for a [SceneObject] that references an external prefab or model asset.
 * Allocated lazily only on mount roots and freed when cleared or unpacked.
 */
internal class SceneSourceMount {
    var source: SceneSource? = null
    var definitions: List<ScenePrefab> = emptyList()
    var resolvedDependencies: Set<ResourceLocation> = emptySet()
    var unresolvedOps: List<PrefabOp>? = null
    var pendingSourceOps: List<PrefabOp>? = null
    var customSourceReloader: (() -> Unit)? = null
    var deferredSyncOnly: Boolean = false
    var sourceReady: Boolean = false
    val imported = linkedSetOf<SceneObject>()
    val defaults = linkedSetOf<SceneComponentRef<SceneObject>>()
    var defaultSource: SceneSource? = null
    var sourceOverridden: Boolean = false
    var hasMountedModel: Boolean = false

    fun isEmpty(): Boolean =
        source == null &&
            resolvedDependencies.isEmpty() &&
            unresolvedOps == null &&
            pendingSourceOps == null &&
            customSourceReloader == null &&
            !deferredSyncOnly &&
            !sourceReady &&
            imported.isEmpty() &&
            defaults.isEmpty() &&
            defaultSource == null &&
            !sourceOverridden &&
            !hasMountedModel
}

internal fun SceneObject.mount(): SceneSourceMount = sourceMount ?: SceneSourceMount().also { sourceMount = it }
private fun SceneObject.pruneMount() {
    if (sourceMount?.isEmpty() == true) sourceMount = null
}

private inline fun SceneObject.updateMount(required: Boolean, change: SceneSourceMount.() -> Unit) {
    val state = sourceMount ?: if (required) mount() else return
    state.change()
    if (!required) pruneMount()
}

internal var SceneObject.resolvedDependencies: Set<ResourceLocation>
    get() = sourceMount?.resolvedDependencies ?: emptySet()
    set(value) = updateMount(value.isNotEmpty()) { resolvedDependencies = value }

internal var SceneObject.unresolvedOps: List<PrefabOp>?
    get() = sourceMount?.unresolvedOps
    set(value) = updateMount(value != null) { unresolvedOps = value }

internal var SceneObject.pendingSourceOps: List<PrefabOp>?
    get() = sourceMount?.pendingSourceOps
    set(value) = updateMount(value != null) { pendingSourceOps = value }

internal var SceneObject.customSourceReloader: (() -> Unit)?
    get() = sourceMount?.customSourceReloader
    set(value) = updateMount(value != null) { customSourceReloader = value }

internal var SceneObject.deferredSyncOnly: Boolean
    get() = sourceMount?.deferredSyncOnly == true
    set(value) = updateMount(value) { deferredSyncOnly = value }

internal var SceneObject.sourceReady: Boolean
    get() = sourceMount?.sourceReady == true
    set(value) = updateMount(value) { sourceReady = value }

internal val SceneObject.defaultSceneSource: SceneSource?
    get() = sourceMount?.defaultSource

internal val SceneObject.isSceneSourceOverridden: Boolean
    get() = sourceMount?.sourceOverridden == true

internal val SceneObject.sourceManagedSources: Boolean
    get() = defaultSceneSource != null && !isSceneSourceOverridden

internal var SceneObject.hasMountedModel: Boolean
    get() = sourceMount?.hasMountedModel == true
    set(value) = updateMount(value) { hasMountedModel = value }

internal fun SceneObject.dependsOn(dependency: ResourceLocation): Boolean =
    dependency in resolvedDependencies || sceneSource?.location?.let(ScenePrefabs::parse) == dependency

internal fun SceneObject.hasPrefabSourceCycle(source: SceneSource): Boolean {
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

internal fun SceneObject.setMountSource(source: SceneSource?) {
    sourceMount?.definitions = emptyList()
    if (source == null) {
        sourceMount?.source = null
        pruneMount()
    } else {
        mount().source = source
    }
}

internal fun SceneObject.updateSceneSource(source: SceneSource?) = setSceneSourceState(source)

internal fun SceneObject.setSceneSourceOverride(source: SceneSource?) =
    setSceneSourceState(source, overridden = true)

internal fun SceneObject.resetSceneSourceOverride() {
    if (isSceneSourceOverridden) setSceneSourceState(defaultSceneSource, overridden = false)
}

internal fun SceneObject.setDefaultSceneSource(source: SceneSource?, ops: List<PrefabOp>?, reload: Boolean = true) {
    if (source == null && defaultSceneSource == null) return
    mount().defaultSource = source
    pendingSourceOps = ops
    if (!isSceneSourceOverridden) {
        if (sceneSource != source) setSceneSourceState(source, overridden = false)
        else if (source != null && reload) reloadMountedSource()
    }
}

internal fun SceneObject.setSceneSourceState(source: SceneSource?, overridden: Boolean? = null) = scene.mutate {
    checkAttached()
    require(!isSynthetic) { "Cannot assign a scene source to a synthetic node" }
    val changed = sceneSource != source
    if (!changed && overridden == null) return@mutate
    if (changed) {
        val failures = SceneFailures()
        clearPrefabSourceContents(failures)
        failures.throwIfAny()
    }
    val authoredOverride = createdId == null && (overridden ?: (source != defaultSceneSource))
    if (isSceneSourceOverridden != authoredOverride) {
        mount().sourceOverridden = authoredOverride
        pruneMount()
        if (!changed) hierarchyChanged(true)
    }
    if (!changed) return@mutate
    setMountSource(source)
    if (createdId != null) pendingSourceOps = null
    resolvedDependencies = emptySet()
    sourceReady = false
    hierarchyChanged(createdId != null || overridden != false)
    if (source != null && scene.context.runsLifecycles) {
        scene.defer {
            if (!isRemoved && !scene.isClosed && sceneSource == source) {
                mountSceneSource()
            }
        }
    }
}

internal fun SceneObject.reloadMountedSource() {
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

internal fun SceneObject.unpackMountedSource() = scene.mutate {
    checkAttached()
    if (sceneSource == null) return@mutate
    sourceMount = null
    unpackDefaults()
    promoteImportedDescendants()
    hierarchyChanged(true)
}

internal fun SceneObject.mountSceneSource() {
    if (isRemoved || scene.isClosed) return
    val current = sceneSource ?: return
    val targetId = ScenePrefabs.parse(current.location) ?: return
    val evaluated = ScenePrefabs.evaluate(targetId, collectAncestorDependencies(), scene.context.side) ?: return
    scene.loadComponents {
        val reload = sourceReady
        if (reload) SceneTreeData.retainSourceOverrides(this)
        PrefabEvaluator.mount(this, evaluated)
        if (reload) generateSequence(this) { it.parent }.last().let { it.worldVariant?.applyPatches(it) }
    }
}

private fun SceneObject.collectAncestorDependencies(): Set<ResourceLocation> {
    val ancestors = LinkedHashSet<ResourceLocation>()
    var current = physicalParent
    while (current != null) {
        current.sceneSource?.location?.let(ScenePrefabs::parse)?.let(ancestors::add)
        ancestors.addAll(current.resolvedDependencies)
        current = current.physicalParent
    }
    return ancestors
}

internal fun SceneObject.enclosingSourceRoot(): SceneObject {
    var current: SceneObject = this
    while (true) {
        if (current.sceneSource != null || current.hasMountedModel) return current
        val parent = current.physicalParent ?: return current
        current = parent
    }
}

internal fun SceneObject.enclosingSourceReady(): Boolean {
    var current: SceneObject? = this
    while (current != null) {
        if (current.sceneSource != null || current.hasMountedModel) return current.sourceReady
        current = current.physicalParent
    }
    return false
}

private fun SceneObject.clearPrefabSourceContents(failures: SceneFailures) {
    val mount = sourceMount ?: return
    for (child in mount.imported.toList()) {
        if (!child.isRemoved) child.removeChildInMutation(failures)
    }
    mount.imported.clear()
    for ((owner, id) in mount.defaults.toList()) {
        if (!owner.isRemoved) owner.removeDefaultComponent(id, failures)
    }
    mount.defaults.clear()
}

private fun SceneObject.promoteImportedDescendants() {
    for (child in physicalChildren.toList()) {
        if (child.isSynthetic) continue
        if (child.createdId == null) {
            val id = UUID.randomUUID()
            val targetName = uniqueAuthoredChildName(child.name)
            child.unpackDefaults()
            if (child.sceneSource == null) child.sourceMount = null
            else {
                child.sourceMount?.imported?.clear()
                child.sourceMount?.defaults?.clear()
                if (child.isSceneSourceOverridden) child.pendingSourceOps = null
                child.sourceMount?.defaultSource = null
                child.sourceMount?.sourceOverridden = false
                child.unresolvedOps = null
            }
            child.promoteImportedToAuthored(id, targetName)
        }
        child.promoteImportedDescendants()
    }
}

/** Indexed once per asset. Nested mounts use the outermost matching override. */
internal class PrefabPlacementIndex(ops: List<PrefabOp>) {
    val poses = HashMap<UUID, TrsTransformF>()
    val disabled = HashSet<UUID>()
    val poseOverrides = HashMap<List<ScenePathSegment>, TrsTransformF>()
    val switchOverrides = HashMap<List<ScenePathSegment>, Boolean>()

    init {
        for (op in ops) when (op) {
            is PrefabOp.AddNode -> {
                op.pose?.let(SceneTreeData::readPose)?.let { poses[op.id] = it }
                if (!op.enabled) disabled += op.id
            }
            is PrefabOp.SetPose -> SceneTreeData.readPose(op.pose)?.let { poseOverrides[op.path] = it }
            is PrefabOp.SetEnabled -> switchOverrides[op.path] = op.enabled
            else -> Unit
        }
    }
}

private inline fun <T : Any> SceneObject.inherited(
    overrides: (PrefabPlacementIndex) -> Map<List<ScenePathSegment>, T>,
    initial: (PrefabPlacementIndex, UUID) -> T?,
): T? {
    if (createdId != null || isSynthetic) return null
    var node = this
    var result: T? = null
    var id = authoredId
    while (node.createdId == null) {
        node = node.parent ?: break
        val mount = node.sourceMount ?: continue
        var path: List<ScenePathSegment>? = null
        for (layer in mount.definitions) {
            val index = layer.placements
            val changes = overrides(index)
            if (changes.isNotEmpty()) {
                if (path == null) path = SceneAddressRewriter.relativePath(node, this)
                val change = changes[path]
                if (change != null) {
                    result = change
                    break
                }
            }
            if (id != null && result == null) result = initial(index, id)
        }
        if (mount.sourceOverridden) break
        if (mount.definitions.isNotEmpty()) id = null
    }
    return result
}

private val IDENTITY_TRANSFORM = TrsTransformF()

internal val SceneObject.defaultEnabled: Boolean
    get() = inherited({ it.switchOverrides }) { index, id -> if (id in index.disabled) false else null } ?: true

internal fun SceneObject.baseTransformOrNull(): TrsTransformF? =
    inherited({ it.poseOverrides }) { index, id -> index.poses[id] } ?: modelSource?.restTransform

internal fun SceneObject.baseTransform(): TrsTransformF = baseTransformOrNull() ?: IDENTITY_TRANSFORM

internal fun SceneObject.poseOverride(): TrsTransformF? =
    localTransform.takeUnless { it.hasSamePoseAs(baseTransform()) }
