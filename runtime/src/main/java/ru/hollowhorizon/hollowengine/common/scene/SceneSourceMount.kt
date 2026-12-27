package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.common.events.ServerEvent
import ru.hollowhorizon.hollowengine.common.events.factory.EventHandler
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngineOrNull
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import java.util.UUID

/**
 * A scene resource was mounted on the logical server, before restoring persistent component
 * state and starting component lifecycles. [owner] is the mounted object or scene, while
 * [stateOwner] identifies the placement whose pending state is supplied by [state].
 */
class SceneSourceMountedEvent(
    val owner: ComponentOwner,
    val source: SceneSource,
    val stateOwner: ComponentOwner,
    val state: CompoundTag?,
) : ServerEvent {
    companion object : EventHandler<SceneSourceMountedEvent>()
}

/**
 * Mount-root state for a [SceneObject] that references an external prefab or model asset.
 * Allocated lazily only on mount roots and freed when cleared or unpacked.
 */
internal class SceneSourceMount {
    var source: SceneSource? = null
    var problem: String? = null
    var definitions: List<ScenePrefab> = emptyList()
    var resolvedDependencies: Set<ResourceLocation> = emptySet()
    var unresolvedOps: List<PrefabOp>? = null
    var pendingSourceOps: List<PrefabOp>? = null
    var customSourceReloader: (() -> Unit)? = null
    var deferredSyncOnly: Boolean = false
    var sourceReady: Boolean = false
    val imported = linkedSetOf<SceneObject>()
    val defaults = linkedSetOf<SceneComponentRef<ComponentOwner>>()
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
    val authoredOverride = isImported && (overridden ?: (source != defaultSceneSource))
    if (isSceneSourceOverridden != authoredOverride) {
        mount().sourceOverridden = authoredOverride
        pruneMount()
        if (!changed) hierarchyChanged(true)
    }
    if (!changed) return@mutate
    sourceProblem = null
    setMountSource(source)
    if (!isImported) pendingSourceOps = null
    resolvedDependencies = emptySet()
    sourceReady = false
    hierarchyChanged(!isImported || overridden != false)
    if (source != null && scene.context.mountsSources) {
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
    if (scene.context.mountsSources) {
        mountSceneSource()
    }
}

internal fun SceneObject.unpackMountedSource() = scene.mutate {
    checkAttached()
    if (sceneSource == null) return@mutate
    for ((owner, id) in sourceMount?.defaults.orEmpty()) {
        if (owner !== scene) continue
        scene.componentSet.defaults?.remove(id)
        scene.clearRemovedDefaultOnAttach(id)
    }
    sourceMount = null
    unpackDefaults()
    promoteImportedDescendants()
    hierarchyChanged(true)
}

fun SceneObject.sourceProblem(source: SceneSource): String? {
    if (source == sceneSource || source.location.isBlank()) return null
    if (source.isModelAsset) return if (ComponentHierarchy.allowsModelSource(this)) null else "This branch does not allow model sources"
    if (hasSourceCycle(source)) return "Cyclic scene source '${source.location}'"
    val id = ScenePrefabs.parse(source.location) ?: return "Invalid scene source '${source.location}'"
    val asset = ScenePrefabs.evaluate(id, collectAncestorDependencies(), scene.context.side) ?: return null
    return PrefabPlacement.check(asset, this, replace = true)
}

internal fun SceneObject.mountSceneSource() {
    if (isRemoved || scene.isClosed) return
    val current = sceneSource ?: return
    val targetId = ScenePrefabs.parse(current.location) ?: return
    val evaluated = ScenePrefabs.evaluate(targetId, collectAncestorDependencies(), scene.context.side) ?: return
    val problem = if (current.isModelAsset) null else PrefabPlacement.check(evaluated, this, replace = true)
    if (sourceProblem != problem) {
        sourceProblem = problem
        hierarchyChanged(false)
    }
    if (problem != null) return
    scene.loadComponents {
        val reload = sourceReady
        if (reload) PrefabOverrides.retainSourceOverrides(this)
        PrefabOpApplier.mount(this, evaluated)
        scene.extensionOrNull<SceneWorldState>()?.requestRestore(this)
        val batch = scene.extensionOrNull<ComponentLoad>()
        if (reload || sourceReady) batch?.patchVariant(placementRoot())
        batch?.sourceMounted(this, current, evaluated)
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
        if (!child.isRemoved) child.removeInternal(failures)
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
        if (child.isImported) {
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
            child.isImported = false
        }
        child.promoteImportedDescendants()
    }
}

/** Indexed once per asset. Nested mounts use the outermost matching override. */
internal class PrefabPlacementIndex(ops: List<PrefabOp>) {
    val poses = HashMap<List<String>, TrsTransformF>()
    val switches = HashMap<List<String>, Boolean>()

    init {
        for (op in ops) when (op) {
            is PrefabOp.AddNode -> {
                val path = op.parent + op.name
                op.pose?.let(SceneTransformSerializer::readPose)?.let { poses[path] = it }
                if (!op.enabled) switches[path] = false
            }
            is PrefabOp.SetPose -> SceneTransformSerializer.readPose(op.pose)?.let { poses[op.path] = it }
            is PrefabOp.SetEnabled -> switches[op.path] = op.enabled
            else -> Unit
        }
    }
}

private inline fun <T : Any> SceneObject.inherited(
    values: (PrefabPlacementIndex) -> Map<List<String>, T>,
): T? {
    if (isSynthetic) return null
    if (this in scene.prefabMount.imported) {
        val path = address.path
        for (layer in scene.prefabMount.definitions) values(layer.placements)[path]?.let { return it }
    }
    if (!isImported) return null
    var node = this
    var result: T? = null
    while (node.isImported) {
        node = node.parent ?: break
        val mount = node.sourceMount ?: continue
        var path: List<String>? = null
        for (layer in mount.definitions) {
            val map = values(layer.placements)
            if (map.isNotEmpty()) {
                if (path == null) path = SceneAddressRewriter.relativePath(node, this)
                val value = map[path]
                if (value != null) {
                    result = value
                    break
                }
            }
        }
        if (mount.sourceOverridden) break
    }
    return result
}

internal val IDENTITY_TRANSFORM = TrsTransformF()

internal val SceneObject.defaultEnabled: Boolean
    get() = inherited { it.switches } ?: true

internal fun SceneObject.baseTransformOrNull(): TrsTransformF? =
    inherited { it.poses } ?: modelSource?.restTransform

internal fun SceneObject.baseTransform(): TrsTransformF = baseTransformOrNull() ?: IDENTITY_TRANSFORM

internal fun SceneObject.poseOverride(): TrsTransformF? =
    SceneConstraintSolver.unconstrainedPose(this).takeUnless { it.hasSamePoseAs(baseTransform()) }

internal fun SceneObject.restPose() =
    scene.poseEngineOrNull?.animatedRestPose(this) ?: SceneConstraintSolver.unconstrainedPose(this)

/** One live source per scene. A failed reload leaves the last valid instance in place. */
fun Scene.setSceneSource(source: SceneSource?) {
    if (source == sceneSource && sourceProblem == null) return
    val next = source?.let {
        val id = requireNotNull(ScenePrefabs.parse(it.location)) { "Invalid source '${it.location}'" }
        requireNotNull(ScenePrefabs.evaluate(id, side = context.side)) { "Missing scene prefab '$id'" }
    }
    if (next != null) PrefabPlacement.check(next, this, replace = true)?.let { throw IllegalArgumentException(it) }
    loadComponents {
        PrefabOpApplier.mountScene(this, next ?: EvaluatedPrefab(EvaluatedNode(), emptyList(), emptySet(), false))
        if (source != sceneSource) extensionOrNull<SceneWorldState>()?.linkedOverrides = CompoundTag()
        prefabMount.source = source
        if (source != null) {
            extensionOrNull<SceneWorldState>()?.ownerVariant?.mountOwner(this)
            extensionOrNull<ComponentLoad>()?.sourceMounted(this, source, requireNotNull(next))
        }
        prefabMount.problem = null
        hierarchyChanged(true)
    }
}

internal fun Scene.reloadSceneSource() {
    val source = sceneSource ?: return
    val id = ScenePrefabs.parse(source.location) ?: return
    val asset = ScenePrefabs.evaluate(id, side = context.side)
    val problem = if (asset == null) "Missing scene prefab '$id'" else PrefabPlacement.check(asset, this, replace = true)
    if (prefabMount.problem != problem) {
        prefabMount.problem = problem
        hierarchyChanged(false)
    }
    if (problem == null && asset != null) loadComponents {
        PrefabOpApplier.mountScene(this, asset)
        extensionOrNull<SceneWorldState>()?.let { state ->
            state.restoreLinked(this)
            state.ownerVariant?.mountOwner(this)
            extensionOrNull<ComponentLoad>()?.restoreWorld(this)
        }
        extensionOrNull<ComponentLoad>()?.sourceMounted(this, source, asset)
    }
}
