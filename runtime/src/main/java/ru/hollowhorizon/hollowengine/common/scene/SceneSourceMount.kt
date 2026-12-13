package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.resources.ResourceLocation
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
    var sourceImportedChildren: MutableSet<SceneObject>? = null
    var sourceDefaultComponents: MutableSet<UUID>? = null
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
            sourceImportedChildren == null &&
            sourceDefaultComponents == null &&
            defaultSource == null &&
            !sourceOverridden &&
            !hasMountedModel
}

private fun SceneObject.mount(): SceneSourceMount = sourceMount ?: SceneSourceMount().also { sourceMount = it }
private fun SceneObject.pruneMount() {
    if (sourceMount?.isEmpty() == true) sourceMount = null
}

internal var SceneObject.resolvedDependencies: Set<ResourceLocation>
    get() = sourceMount?.resolvedDependencies ?: emptySet()
    set(value) {
        if (value.isEmpty()) {
            sourceMount?.resolvedDependencies = emptySet()
            pruneMount()
        } else {
            mount().resolvedDependencies = value
        }
    }

internal var SceneObject.unresolvedOps: List<PrefabOp>?
    get() = sourceMount?.unresolvedOps
    set(value) {
        if (value == null) {
            sourceMount?.unresolvedOps = null
            pruneMount()
        } else {
            mount().unresolvedOps = value
        }
    }

internal var SceneObject.pendingSourceOps: List<PrefabOp>?
    get() = sourceMount?.pendingSourceOps
    set(value) {
        if (value == null) {
            sourceMount?.pendingSourceOps = null
            pruneMount()
        } else {
            mount().pendingSourceOps = value
        }
    }

internal var SceneObject.customSourceReloader: (() -> Unit)?
    get() = sourceMount?.customSourceReloader
    set(value) {
        if (value == null) {
            sourceMount?.customSourceReloader = null
            pruneMount()
        } else {
            mount().customSourceReloader = value
        }
    }

internal var SceneObject.deferredSyncOnly: Boolean
    get() = sourceMount?.deferredSyncOnly == true
    set(value) {
        if (!value) {
            sourceMount?.deferredSyncOnly = false
            pruneMount()
        } else {
            mount().deferredSyncOnly = true
        }
    }

internal var SceneObject.sourceReady: Boolean
    get() = sourceMount?.sourceReady == true
    set(value) {
        if (!value) {
            sourceMount?.sourceReady = false
            pruneMount()
        } else {
            mount().sourceReady = true
        }
    }

internal var SceneObject.sourceImportedChildren: MutableSet<SceneObject>?
    get() = sourceMount?.sourceImportedChildren
    set(value) {
        if (value == null) {
            sourceMount?.sourceImportedChildren = null
            pruneMount()
        } else {
            mount().sourceImportedChildren = value
        }
    }

internal var SceneObject.sourceDefaultComponents: MutableSet<UUID>?
    get() = sourceMount?.sourceDefaultComponents
    set(value) {
        if (value == null) {
            sourceMount?.sourceDefaultComponents = null
            pruneMount()
        } else {
            mount().sourceDefaultComponents = value
        }
    }

internal val SceneObject.defaultSceneSource: SceneSource?
    get() = sourceMount?.defaultSource

internal val SceneObject.isSceneSourceOverridden: Boolean
    get() = sourceMount?.sourceOverridden == true

internal val SceneObject.sourceManagedSources: Boolean
    get() = defaultSceneSource != null && !isSceneSourceOverridden

internal var SceneObject.hasMountedModel: Boolean
    get() = sourceMount?.hasMountedModel == true
    set(value) {
        if (!value) {
            sourceMount?.hasMountedModel = false
            pruneMount()
        } else {
            mount().hasMountedModel = true
        }
    }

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
        if (!changed) hierarchyChanged(isPersistent)
    }
    if (!changed) return@mutate
    setMountSource(source)
    if (createdId != null) pendingSourceOps = null
    resolvedDependencies = emptySet()
    sourceReady = false
    hierarchyChanged(isPersistent)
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
    clearBaselines()
    promoteImportedDescendants()
    hierarchyChanged(isPersistent)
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
    sourceImportedChildren?.toList()?.forEach { child ->
        if (!child.isRemoved) child.removeChildInMutation(failures)
    }
    sourceImportedChildren = null
    sourceDefaultComponents?.toList()?.forEach { oldId ->
        removeDefaultComponent(oldId, failures)
    }
    sourceDefaultComponents = null
}

private fun SceneObject.promoteImportedDescendants() {
    for (child in physicalChildren.toList()) {
        if (child.isSynthetic || !child.isPersistent) continue
        if (child.createdId == null) {
            val id = UUID.randomUUID()
            val targetName = uniqueAuthoredChildName(child.name)
            child.clearBaselines()
            if (child.sceneSource == null) child.sourceMount = null
            else {
                child.sourceImportedChildren = null
                child.sourceDefaultComponents = null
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
