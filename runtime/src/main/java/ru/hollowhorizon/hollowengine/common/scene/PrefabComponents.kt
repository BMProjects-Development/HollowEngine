package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.api.schema.GeneratedAccess
import ru.hollowhorizon.hollowengine.api.schema.published
import ru.hollowhorizon.hollowengine.api.schema.schema
import java.util.UUID

internal data class DefaultComponent(val value: Any, val enabled: Boolean)

internal val SceneObject.defaultComponents get() = componentState?.defaults

internal var SceneObject.removedDefaults: MutableSet<UUID>?
    get() = componentState?.removedDefaults
    set(value) {
        if (value != null || componentState != null) componentSet.removedDefaults = value
    }

internal fun SceneObject.defaultComponentEntry(id: UUID): DefaultComponent? = defaultComponents?.get(id)

internal fun SceneObject.isUnchangedDefault(id: UUID, value: Any): Boolean {
    val default = defaultComponents?.get(id) ?: return false
    return default.value == value && persistedComponentEnabled(id) == default.enabled
}

internal fun SceneObject.setDefaultComponent(id: UUID, value: Any, enabled: Boolean = true) {
    val map = defaultComponents ?: LinkedHashMap<UUID, DefaultComponent>().also { componentSet.defaults = it }
    val attached = component(id)
    if (value is Component && attached is Component && attached::class == value::class && map[id]?.value === attached) {
        val previous = map.put(id, DefaultComponent(attached, enabled))
        val current = attached as GeneratedAccess
        val incoming = value as GeneratedAccess
        for (field in attached.schema().persistent) incoming.heWrite(field.index, current.heRead(field.index))
        setComponent(id, value)
        if (componentEnabled(id) == previous?.enabled && previous.enabled != enabled) {
            setComponentEnabled(id, enabled)
        }
        return
    }
    val baseline = if (value is Updatable<*>) value.trySnapshot() else published(value)
    val nextDefault = DefaultComponent(baseline, enabled)
    val previousDefault = map.put(id, nextDefault)
    if (removedDefaults?.contains(id) == true) return
    val current = persistedComponent(id)
    val currentEnabled = current != null && persistedComponentEnabled(id)
    if (SceneComponentData.isUnknown(value)) {
        if (current == null) restoreUnknown(value, id)
        return
    }
    if (current == null) {
        if (previousDefault == null && component(id) == null) {
            attach(if (value is Updatable<*>) value.trySnapshot() else value, id, enabled)
        }
    } else if (previousDefault != null && current == previousDefault.value && currentEnabled == previousDefault.enabled) {
        if (current != value || currentEnabled != enabled) {
            val fresh = if (value is Updatable<*>) value.trySnapshot() else value
            if (current::class == value::class) {
                if (current != fresh) setComponent(id, fresh)
                if (currentEnabled != enabled) setComponentEnabled(id, enabled)
            } else {
                detachInternal(id, recordDefaultRemoval = false)
                attach(fresh, id, enabled)
            }
        }
    }
}

internal fun SceneObject.removeDefaultComponent(id: UUID, failures: SceneFailures? = null) {
    val previousDefault = defaultComponents?.remove(id)
    if (defaultComponents?.isEmpty() == true) componentSet.defaults = null
    removedDefaults?.let { removed ->
        if (removed.remove(id) && removed.isEmpty()) removedDefaults = null
    }
    val current = persistedComponent(id)
    val currentEnabled = persistedComponentEnabled(id)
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
