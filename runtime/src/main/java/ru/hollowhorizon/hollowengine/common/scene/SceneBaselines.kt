package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import java.util.IdentityHashMap
import java.util.UUID

internal data class DefaultComponent(val value: Any, val enabled: Boolean)

/**
 * Provenance and baseline-default tracking for nodes populated from a prefab or model asset.
 * Stored once per scene in [SceneNodeBaselines] and pruned whenever a node returns to plain authored state.
 */
internal class MountedNodeBaseline {
    var defaultComponents: MutableMap<UUID, DefaultComponent>? = null
    var removedDefaults: MutableSet<UUID>? = null
    var enclosingImportedChildren: MutableSet<SceneObject>? = null
    var enclosingDefaultComponents: MutableSet<UUID>? = null
    var defaultEnabled: Boolean = true
    var defaultRestTransform: TrsTransformF? = null
    var restTransformOverride: TrsTransformF? = null

    fun isEmpty(): Boolean =
        defaultComponents == null &&
            removedDefaults == null &&
            enclosingImportedChildren == null &&
            enclosingDefaultComponents == null &&
            defaultEnabled &&
            defaultRestTransform == null &&
            restTransformOverride == null
}

internal class SceneNodeBaselines : AutoCloseable {
    private val byNode = IdentityHashMap<SceneObject, MountedNodeBaseline>()

    operator fun get(node: SceneObject): MountedNodeBaseline? = byNode[node]

    fun getOrCreate(node: SceneObject): MountedNodeBaseline =
        byNode.getOrPut(node, ::MountedNodeBaseline)

    fun prune(node: SceneObject) {
        val entry = byNode[node] ?: return
        if (entry.isEmpty()) byNode.remove(node)
    }

    fun remove(node: SceneObject) {
        byNode.remove(node)
    }

    override fun close() {
        byNode.clear()
    }
}

private val IDENTITY_TRANSFORM = TrsTransformF()

private fun SceneObject.baselinesOrNull(): SceneNodeBaselines? = scene.extensionOrNull<SceneNodeBaselines>()
private fun SceneObject.baselineOrNull(): MountedNodeBaseline? = baselinesOrNull()?.get(this)
private fun SceneObject.ensureBaseline(): MountedNodeBaseline = scene.extension(::SceneNodeBaselines).getOrCreate(this)
private fun SceneObject.pruneBaseline() {
    baselinesOrNull()?.prune(this)
}

internal fun SceneObject.clearBaselines() {
    baselinesOrNull()?.remove(this)
}

internal var SceneObject.defaultComponents: MutableMap<UUID, DefaultComponent>?
    get() = baselineOrNull()?.defaultComponents
    set(value) {
        if (value == null) {
            baselineOrNull()?.let {
                it.defaultComponents = null
                pruneBaseline()
            }
        } else {
            ensureBaseline().defaultComponents = value
        }
    }

internal var SceneObject.removedDefaults: MutableSet<UUID>?
    get() = baselineOrNull()?.removedDefaults
    set(value) {
        if (value == null) {
            baselineOrNull()?.let {
                it.removedDefaults = null
                pruneBaseline()
            }
        } else {
            ensureBaseline().removedDefaults = value
        }
    }

internal var SceneObject.enclosingImportedChildren: MutableSet<SceneObject>?
    get() = baselineOrNull()?.enclosingImportedChildren
    set(value) {
        if (value == null) {
            baselineOrNull()?.let {
                it.enclosingImportedChildren = null
                pruneBaseline()
            }
        } else {
            ensureBaseline().enclosingImportedChildren = value
        }
    }

internal var SceneObject.enclosingDefaultComponents: MutableSet<UUID>?
    get() = baselineOrNull()?.enclosingDefaultComponents
    set(value) {
        if (value == null) {
            baselineOrNull()?.let {
                it.enclosingDefaultComponents = null
                pruneBaseline()
            }
        } else {
            ensureBaseline().enclosingDefaultComponents = value
        }
    }

internal val SceneObject.defaultEnabled: Boolean
    get() = baselineOrNull()?.defaultEnabled ?: true

internal val SceneObject.defaultRestTransform: TrsTransformF?
    get() = baselineOrNull()?.defaultRestTransform

internal val SceneObject.restTransformOverride: TrsTransformF?
    get() = baselineOrNull()?.restTransformOverride

internal fun SceneObject.isRestTransformOverridden(): Boolean {
    val baseline = baselineOrNull() ?: return false
    val override = baseline.restTransformOverride ?: return false
    val base = baseline.defaultRestTransform ?: modelSource?.restTransform
    return base == null || !override.hasSamePoseAs(base)
}

internal fun SceneObject.removeDefaultComponentInMutation(id: UUID, failures: SceneFailures) {
    val previousDefault = defaultComponents?.remove(id)
    if (defaultComponents?.isEmpty() == true) defaultComponents = null
    removedDefaults?.let { removed ->
        if (removed.remove(id) && removed.isEmpty()) removedDefaults = null
    }
    val current = if (isPersistent) persistedComponent(id) else component(id)
    val currentEnabled = if (isPersistent) persistedComponentEnabled(id) else componentEnabled(id)
    if (previousDefault != null && current == previousDefault.value && currentEnabled == previousDefault.enabled) {
        removeComponentInMutation(id, failures)
    }
}

internal fun SceneObject.setDefaultEnabled(value: Boolean) {
    val previous = defaultEnabled
    if (previous == value) return
    if (value) {
        baselineOrNull()?.defaultEnabled = true
        pruneBaseline()
    } else {
        ensureBaseline().defaultEnabled = false
    }
    if (enabled == previous) setEnabled(value)
}

internal fun SceneObject.setDefaultRestTransform(transform: TrsTransformF?) {
    checkAttached()
    require(createdId == null && !isSynthetic) { "Default rest overrides require an imported scene object" }
    if (transform == null) {
        baselineOrNull()?.let {
            it.defaultRestTransform = null
            pruneBaseline()
        }
    } else {
        ensureBaseline().defaultRestTransform = TrsTransformF().set(transform)
    }
    if (baselineOrNull()?.restTransformOverride == null) {
        val effective = defaultRestTransform ?: modelSource?.restTransform ?: IDENTITY_TRANSFORM
        if (!localTransform.hasSamePoseAs(effective)) localTransform.set(effective)
    }
    scene.notifyChanged(SceneChangedEvent.Kind.HIERARCHY, persistent = isPersistent, node = this)
}

internal fun SceneObject.setRestTransformOverride(transform: TrsTransformF?) = scene.mutate {
    checkAttached()
    require(createdId == null && !isSynthetic) { "Rest overrides require an imported scene object" }
    val base = defaultRestTransform ?: modelSource?.restTransform
    if (transform == null || (base != null && transform.hasSamePoseAs(base))) {
        val hadOverride = baselineOrNull()?.restTransformOverride != null
        baselineOrNull()?.let {
            it.restTransformOverride = null
            pruneBaseline()
        }
        val effective = base ?: IDENTITY_TRANSFORM
        val changed = !localTransform.hasSamePoseAs(effective)
        if (changed) localTransform.set(effective)
        else if (hadOverride && isPersistent) scene.saving.markChanged(SceneChangedEvent.Kind.TRANSFORM, this)
    } else {
        ensureBaseline().restTransformOverride = TrsTransformF().set(transform)
        localTransform.set(transform)
        if (isPersistent) scene.saving.markChanged(SceneChangedEvent.Kind.TRANSFORM, this)
    }
}

internal fun SceneObject.defaultComponentEntry(id: UUID): DefaultComponent? = defaultComponents?.get(id)

internal fun SceneObject.isUnchangedDefault(id: UUID, value: Any): Boolean {
    val default = defaultComponents?.get(id) ?: return false
    return default.value == value && persistedComponentEnabled(id) == default.enabled
}

internal fun SceneObject.setDefaultComponent(id: UUID, value: Any, enabled: Boolean = true) {
    val map = defaultComponents ?: LinkedHashMap<UUID, DefaultComponent>().also { defaultComponents = it }
    val baseline = if (value is Updatable<*>) value.trySnapshot() else value
    val nextDefault = DefaultComponent(baseline, enabled)
    val previousDefault = map.put(id, nextDefault)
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

internal fun SceneObject.removeDefaultComponent(id: UUID) {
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

internal fun SceneObject.applyRemovedDefaults(ids: Set<UUID>, isSynced: (UUID) -> Boolean) {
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
    if (changed) scene.notifyChanged(SceneChangedEvent.Kind.COMPONENT, persistent = isPersistent, node = this)
}

internal fun SceneObject.clearRemovedDefaultOnAttach(id: UUID) {
    removedDefaults?.let { removed ->
        if (removed.remove(id) && removed.isEmpty()) removedDefaults = null
    }
}

internal fun SceneObject.recordDefaultRemovalOnDetach(id: UUID) {
    if (defaultComponents?.containsKey(id) != true) return
    val removed = removedDefaults ?: LinkedHashSet<UUID>().also { removedDefaults = it }
    if (removed.add(id)) scene.notifyChanged(SceneChangedEvent.Kind.COMPONENT, persistent = isPersistent, node = this)
}
