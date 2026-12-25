package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.api.schema.GeneratedAccess
import ru.hollowhorizon.hollowengine.common.scripting.nodes.ClientNodeBinding
import ru.hollowhorizon.hollowengine.api.schema.schema
import java.util.UUID

/** Recreates an unbound value from the shared resource or model when an edit needs it. */
internal fun interface ComponentDefinition {
    fun create(): SceneComponentData.Value?
}

internal val ComponentOwner.defaultComponents get() = storeOrNull?.defaults

internal var ComponentOwner.removedDefaults: MutableSet<UUID>?
    get() = storeOrNull?.removedDefaults
    set(value) {
        if (value != null || storeOrNull != null) componentSet.removedDefaults = value
    }

internal fun ComponentOwner.hasDefaultComponent(id: UUID): Boolean = defaultComponents?.containsKey(id) == true

internal fun ComponentOwner.createDefaultComponent(id: UUID) = defaultComponents?.get(id)?.create()

internal fun ComponentOwner.isUnchangedDefault(id: UUID, value: Any): Boolean {
    val default = createDefaultComponent(id) ?: return false
    return sameComponentConfig(default.data, value) && componentEnabled(id) == default.enabled
}

internal fun sameComponentConfig(a: Any, b: Any): Boolean {
    if (a === b) return true
    if (a is ClientNodeBinding && b is ClientNodeBinding) return a.path == b.path && a.fields == b.fields
    if (a is ComponentConfig && b is ComponentConfig) return a.sameFields(b)
    if (a is ComponentConfig && b is Component) return sameComponentConfig(b, a)
    if (a is Component && b is ComponentConfig) {
        if (ComponentRegistry.typeOf(a) != b.type) return false
        val access = a as GeneratedAccess
        return b.type.schema.configuration.all { it !in b || access.heRead(it.index) == b[it] }
    }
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

internal fun ComponentOwner.setDefaultComponent(id: UUID, definition: ComponentDefinition): Boolean {
    val (value, enabled) = definition.create() ?: return false
    if (!SceneComponentData.isUnknown(value) && attachmentProblem(value, local = false, replacing = id) != null) return false
    val map = defaultComponents ?: linkedMapOf<UUID, ComponentDefinition>().also { componentSet.defaults = it }
    val previous = map.put(id, definition)
    if (removedDefaults?.contains(id) == true) return true
    val attached = component(id)
    if (SceneComponentData.isUnknown(value)) {
        if (attached == null) componentSet.restoreUnknown(value, id)
        return true
    }
    if (attached == null) {
        if (previous == null) attach(value, id, enabled)
        return true
    }
    val previousDefault = previous?.create() ?: return true
    if (attached is Component && value is ComponentConfig && previousDefault.data is ComponentConfig &&
        ComponentRegistry.typeOf(attached) == value.type
    ) {
        val old = previousDefault.data
        val current = attached as GeneratedAccess
        for (field in value.type.schema.configuration) {
            if (field.persistent || field !in value) continue
            if (field !in old || current.heRead(field.index) == old[field]) current.heAssign(field.index, value[field])
        }
        if (componentEnabled(id) == previousDefault.enabled && previousDefault.enabled != enabled)
            setComponentEnabled(id, enabled)
        return true
    }
    if (attached is Component && value is Component && value !is ClientNodeBinding &&
        ComponentRegistry.canonicalType(attached::class) == ComponentRegistry.canonicalType(value::class)
    ) {
        val prev = previousDefault.data as? GeneratedAccess
        val current = attached as? GeneratedAccess
        val incoming = value as? GeneratedAccess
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
            if (anyUpdated) setComponent(id, value)
            if (componentEnabled(id) == previousDefault.enabled && previousDefault.enabled != enabled) {
                setComponentEnabled(id, enabled)
            }
            return true
        }
    }
    val wasDefault = sameComponentConfig(attached, previousDefault.data) &&
        componentEnabled(id) == previousDefault.enabled
    if (wasDefault) {
        detachInternal(id, recordDefaultRemoval = false)
        attach(value, id, enabled)
    }
    return true
}

internal fun ComponentOwner.removeDefaultComponent(id: UUID, failures: SceneFailures? = null) {
    val previousDefault = defaultComponents?.remove(id)?.create()
    if (defaultComponents?.isEmpty() == true) componentSet.defaults = null
    removedDefaults?.let { removed ->
        if (removed.remove(id) && removed.isEmpty()) removedDefaults = null
    }
    val current = component(id)
    val currentEnabled = componentEnabled(id)
    if (previousDefault != null && sameComponentConfig(current ?: return, previousDefault.data) && currentEnabled == previousDefault.enabled) {
        if (failures != null) componentSet.removeInMutation(id, failures)
        else detachInternal(id, recordDefaultRemoval = false)
    }
}

internal fun ComponentOwner.applyRemovedDefaults(ids: Set<UUID>, isSynced: (UUID) -> Boolean) {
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

internal fun ComponentOwner.clearRemovedDefaultOnAttach(id: UUID) {
    removedDefaults?.let { removed ->
        if (removed.remove(id) && removed.isEmpty()) removedDefaults = null
    }
}

internal fun ComponentOwner.recordDefaultRemovalOnDetach(id: UUID) {
    if (defaultComponents?.containsKey(id) != true) return
    val removed = removedDefaults ?: LinkedHashSet<UUID>().also { removedDefaults = it }
    if (removed.add(id)) removedDefaultsChanged { setOf(id) }
}
