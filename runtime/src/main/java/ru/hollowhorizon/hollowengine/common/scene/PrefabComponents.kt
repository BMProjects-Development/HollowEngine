package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.api.schema.GeneratedAccess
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
    return sameComponentConfig(default.value, value) && componentEnabled(id) == default.enabled
}

internal fun sameComponentConfig(a: Any, b: Any): Boolean {
    if (a === b) return true
    if (a is Component && b is Component) {
        if (ComponentRegistry.canonicalType(a::class) != ComponentRegistry.canonicalType(b::class)) {
            return false
        }
        val accessA = a as? GeneratedAccess ?: return false
        val accessB = b as? GeneratedAccess ?: return false
        val schema = a.schema()
        for (field in schema.configuration) {
            if (accessA.heRead(field.index) != accessB.heRead(field.index)) return false
        }
        return true
    }
    return a == b
}

internal fun SceneObject.setDefaultComponent(id: UUID, value: Any, enabled: Boolean = true) {
    val map = defaultComponents ?: LinkedHashMap<UUID, DefaultComponent>().also { componentSet.defaults = it }
    val attached = component(id)
    val previousDefault = map[id]
    if (SceneComponentData.isUnknown(value)) {
        map[id] = DefaultComponent(value, enabled)
        if (removedDefaults?.contains(id) != true && attached == null) restoreUnknown(value, id)
        return
    }
    val component = value as Component
    map[id] = DefaultComponent(component.cloneConfig(), enabled)
    if (removedDefaults?.contains(id) == true) return
    if (attached == null) {
        if (previousDefault == null) attach(component, id, enabled)
        return
    }
    if (previousDefault == null) return
    if (attached is Component &&
        ComponentRegistry.canonicalType(attached::class) == ComponentRegistry.canonicalType(component::class)
    ) {
        val prev = previousDefault.value as? GeneratedAccess
        val current = attached as? GeneratedAccess
        val incoming = component as? GeneratedAccess
        if (prev != null && current != null && incoming != null) {
            var anyUpdated = false
            for (field in attached.schema().configuration) {
                val curVal = current.heRead(field.index)
                val prevVal = prev.heRead(field.index)
                val incVal = incoming.heRead(field.index)
                if (field.persistent || curVal != prevVal) {
                    incoming.heWrite(field.index, curVal)
                } else if (curVal != incVal) {
                    anyUpdated = true
                }
            }
            if (anyUpdated) setComponent(id, component)
            if (componentEnabled(id) == previousDefault.enabled && previousDefault.enabled != enabled) {
                setComponentEnabled(id, enabled)
            }
            return
        }
    }
    val wasDefault = sameComponentConfig(attached, previousDefault.value) &&
        componentEnabled(id) == previousDefault.enabled
    if (wasDefault) {
        detachInternal(id, recordDefaultRemoval = false)
        attach(component, id, enabled)
    }
}

internal fun SceneObject.removeDefaultComponent(id: UUID, failures: SceneFailures? = null) {
    val previousDefault = defaultComponents?.remove(id)
    if (defaultComponents?.isEmpty() == true) componentSet.defaults = null
    removedDefaults?.let { removed ->
        if (removed.remove(id) && removed.isEmpty()) removedDefaults = null
    }
    val current = component(id)
    val currentEnabled = componentEnabled(id)
    if (previousDefault != null && sameComponentConfig(current ?: return, previousDefault.value) && currentEnabled == previousDefault.enabled) {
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
