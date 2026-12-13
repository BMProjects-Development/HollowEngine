package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.api.schema.published
import ru.hollowhorizon.hollowengine.api.schema.schema
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import java.util.*

internal data class DefaultComponent(val value: Any, val enabled: Boolean)

internal class PersistedTransform(
    private val node: SceneObject,
    initial: TrsTransformF,
) : TrsTransformF() {
    internal var active: Boolean = false

    init {
        translation.set(initial.translation)
        rotation.set(initial.rotation)
        scale.set(initial.scale)
        super.markDirty()
    }

    override fun markDirty() {
        super.markDirty()
        node.onPersistedTransformChanged(this)
    }
}

/**
 * Provenance, prefab-default, and persisted-transform tracking for scene nodes.
 * Stored once per scene in [SceneNodeBaselines] and pruned whenever a node returns to plain default state.
 */
internal class MountedNodeBaseline {
    var defaultComponents: MutableMap<UUID, DefaultComponent>? = null
    var removedDefaults: MutableSet<UUID>? = null
    var enclosingImportedChildren: MutableSet<SceneObject>? = null
    var enclosingDefaultComponents: MutableSet<UUID>? = null
    var defaultEnabled: Boolean = true
    var persistedEnabled: Boolean? = null
    var prefabTransform: TrsTransformF? = null
    var persistedTransform: PersistedTransform? = null

    fun isEmpty(): Boolean =
        defaultComponents == null && removedDefaults == null && enclosingImportedChildren == null &&
            enclosingDefaultComponents == null && defaultEnabled && persistedEnabled == null &&
            prefabTransform == null && persistedTransform == null
}

internal class SceneNodeBaselines : AutoCloseable {
    private val byNode = IdentityHashMap<SceneObject, MountedNodeBaseline>()

    operator fun get(node: SceneObject): MountedNodeBaseline? = byNode[node]

    fun getOrCreate(node: SceneObject): MountedNodeBaseline = byNode.getOrPut(node, ::MountedNodeBaseline)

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

internal val SceneObject.prefabTransform: TrsTransformF?
    get() = baselineOrNull()?.prefabTransform

internal fun SceneObject.baseTransformOrNull(): TrsTransformF? = prefabTransform ?: modelSource?.restTransform

internal fun SceneObject.baseTransform(): TrsTransformF = baseTransformOrNull() ?: IDENTITY_TRANSFORM

private fun SceneObject.matchesBaseTransform(transform: TrsTransformF): Boolean {
    val base = baseTransformOrNull()
    return if (base != null) transform.hasSamePoseAs(base) else transform.hasIdentityPose()
}

internal fun SceneObject.getPersistedTransformOrNull(): TrsTransformF? {
    val persisted = baselineOrNull()?.persistedTransform ?: return null
    if (!persisted.active || matchesBaseTransform(persisted)) return null
    return persisted
}

internal fun SceneObject.getOrCreatePersistedTransform(): TrsTransformF {
    checkAttached()
    val baseline = ensureBaseline()
    val existing = baseline.persistedTransform
    if (existing != null) return existing
    return PersistedTransform(this, baseTransform()).also { baseline.persistedTransform = it }
}

internal fun SceneObject.clearPersistedTransform() {
    checkAttached()
    val baseline = baselineOrNull()
    val existing = baseline?.persistedTransform
    val wasActive = existing?.active == true
    if (existing != null) {
        existing.active = false
        baseline.persistedTransform = null
        pruneBaseline()
    }
    val effective = baseTransform()
    if (!localTransform.hasSamePoseAs(effective)) localTransform.set(effective)
    if (wasActive && isPersistent) {
        transformChanged()
    }
}

internal fun SceneObject.onPersistedTransformChanged(transform: PersistedTransform) {
    if (isRemoved || scene.isClosed) return
    val baseline = baselineOrNull()
    if (baseline?.persistedTransform !== transform) return
    if (matchesBaseTransform(transform)) {
        val wasActive = transform.active
        transform.active = false
        baseline.persistedTransform = null
        pruneBaseline()
        val effective = baseTransform()
        if (!localTransform.hasSamePoseAs(effective)) localTransform.set(effective)
        if (wasActive && isPersistent) {
            transformChanged()
        }
    } else {
        transform.active = true
        if (!localTransform.hasSamePoseAs(transform)) localTransform.set(transform)
        if (isPersistent) {
            transformChanged()
        }
    }
}

internal fun SceneObject.dropUnmodifiedPersistedCache() {
    val baseline = baselineOrNull() ?: return
    val existing = baseline.persistedTransform ?: return
    if (!existing.active) {
        baseline.persistedTransform = null
        pruneBaseline()
    }
}

internal fun SceneObject.getPersistedEnabled(): Boolean =
    baselineOrNull()?.persistedEnabled ?: defaultEnabled

internal fun SceneObject.getPersistedEnabledOrNull(): Boolean? =
    baselineOrNull()?.persistedEnabled?.takeIf { it != defaultEnabled }

internal fun SceneObject.setPersistedEnabledValue(value: Boolean) = scene.mutate {
    checkAttached()
    val previousPersisted = getPersistedEnabled()
    val baseline = baselineOrNull()
    if (value == defaultEnabled) {
        if (baseline?.persistedEnabled != null) {
            baseline.persistedEnabled = null
            pruneBaseline()
        }
    } else {
        ensureBaseline().persistedEnabled = value
    }
    val runtimeChanged = enabled != value
    val persistedChanged = isPersistent && previousPersisted != value
    if (!runtimeChanged && !persistedChanged) return@mutate
    if (runtimeChanged) applyEnabledState(value)
    hierarchyChanged(persistedChanged)
    if (runtimeChanged) {
        val failures = SceneFailures()
        refreshActivity(failures)
        failures.throwIfAny()
    }
}

internal fun SceneObject.clearPersistedEnabled() = setPersistedEnabledValue(defaultEnabled)

internal fun SceneObject.setDefaultEnabled(value: Boolean) {
    val previous = defaultEnabled
    if (previous == value) return
    val baseline = baselineOrNull()
    val hadOverride = baseline?.persistedEnabled != null
    if (value) {
        baseline?.defaultEnabled = true
        pruneBaseline()
    } else {
        ensureBaseline().defaultEnabled = false
    }
    if (!hadOverride) {
        if (enabled == previous) {
            scene.mutate {
                applyEnabledState(value)
                hierarchyChanged(isPersistent)
                val failures = SceneFailures()
                refreshActivity(failures)
                failures.throwIfAny()
            }
        }
    } else if (baseline.persistedEnabled == value) {
        baseline.persistedEnabled = null
        pruneBaseline()
    }
}

internal fun SceneObject.setPrefabTransform(transform: TrsTransformF?) {
    checkAttached()
    require(createdId == null && !isSynthetic) { "Prefab transforms require an imported scene object" }
    if (transform == null) {
        baselineOrNull()?.let {
            it.prefabTransform = null
            pruneBaseline()
        }
    } else {
        ensureBaseline().prefabTransform = TrsTransformF().set(transform)
    }
    val baseline = baselineOrNull()
    val persisted = baseline?.persistedTransform
    if (persisted != null && (!persisted.active || matchesBaseTransform(persisted))) {
        persisted.active = false
        baseline.persistedTransform = null
        pruneBaseline()
    }
    if (persistedTransformOrNull == null) {
        val effective = baseTransform()
        if (!localTransform.hasSamePoseAs(effective)) localTransform.set(effective)
    }
    hierarchyChanged(isPersistent)
}

internal fun SceneObject.defaultComponentEntry(id: UUID): DefaultComponent? = defaultComponents?.get(id)

internal fun SceneObject.isUnchangedDefault(id: UUID, value: Any): Boolean {
    val default = defaultComponents?.get(id) ?: return false
    return default.value == value && persistedComponentEnabled(id) == default.enabled
}

internal fun SceneObject.setDefaultComponent(id: UUID, value: Any, enabled: Boolean = true) {
    val map = defaultComponents ?: LinkedHashMap<UUID, DefaultComponent>().also { defaultComponents = it }
    val attached = component(id)
    if (value is Component && attached is Component && attached::class == value::class && map[id]?.value === attached) {
        val previous = map.put(id, DefaultComponent(attached, enabled))
        val codec = attached.schema().stateCodec
        if (codec.fields.isNotEmpty()) codec.restore(value, codec.save(attached))
        setComponent(id, value, persist = isPersistent)
        if (componentEnabled(id) == previous?.enabled && previous.enabled != enabled) {
            setComponentEnabled(id, enabled, persist = isPersistent)
        }
        return
    }
    val baseline = if (value is Updatable<*>) value.trySnapshot() else published(value)
    val nextDefault = DefaultComponent(baseline, enabled)
    val previousDefault = map.put(id, nextDefault)
    if (removedDefaults?.contains(id) == true) return
    val current = if (isPersistent) persistedComponent(id) else component(id)
    val currentEnabled = current != null && if (isPersistent) persistedComponentEnabled(id) else componentEnabled(id)
    if (SceneComponentData.isUnknown(value)) {
        if (current == null) restoreUnknown(value, id)
        return
    }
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

internal fun SceneObject.removeDefaultComponent(id: UUID, failures: SceneFailures? = null) {
    val previousDefault = defaultComponents?.remove(id)
    if (defaultComponents?.isEmpty() == true) defaultComponents = null
    removedDefaults?.let { removed ->
        if (removed.remove(id) && removed.isEmpty()) removedDefaults = null
    }
    val current = if (isPersistent) persistedComponent(id) else component(id)
    val currentEnabled = if (isPersistent) persistedComponentEnabled(id) else componentEnabled(id)
    if (previousDefault != null && current == previousDefault.value && currentEnabled == previousDefault.enabled) {
        if (failures != null) removeComponentInMutation(id, failures)
        else detachInternal(id, recordDefaultRemoval = false)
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
    if (changed) removedDefaultsChanged { (current.orEmpty() - next) + (next - current.orEmpty()) }
}

internal fun SceneObject.clearRemovedDefaultOnAttach(id: UUID) {
    removedDefaults?.let { removed ->
        if (removed.remove(id) && removed.isEmpty()) removedDefaults = null
    }
}

internal fun SceneObject.recordDefaultRemovalOnDetach(id: UUID) {
    if (defaultComponents?.containsKey(id) != true) return
    val removed = removedDefaults ?: LinkedHashSet<UUID>().also { removedDefaults = it }
    if (removed.add(id)) removedDefaultsChanged { setOf(id) }
}
