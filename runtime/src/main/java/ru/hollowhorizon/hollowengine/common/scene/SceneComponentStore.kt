package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeScriptComponent
import ru.hollowhorizon.hollowengine.api.schema.GeneratedAccess
import ru.hollowhorizon.hollowengine.api.schema.published
import ru.hollowhorizon.hollowengine.common.events.factory.post
import java.util.UUID

internal class SceneComponentStore(private val owner: ComponentOwner) {
    var defaults: MutableMap<UUID, DefaultComponent>? = null
    var removedDefaults: MutableSet<UUID>? = null
    private val entries = linkedMapOf<UUID, ComponentEntry>()
    private var snapshot: Map<UUID, Any>? = null
    val components: Map<UUID, Any>
        get() = snapshot ?: buildMap(entries.size) {
            for ((id, entry) in this@SceneComponentStore.entries) put(id, entry.data)
        }.also { snapshot = it }

    fun component(id: UUID): Any? = entries[id]?.data

    fun persistedComponent(id: UUID): Any? = entries[id]?.takeIf { it.persistent }?.saved

    fun entry(id: UUID): ComponentEntry? = entries[id]

    fun runtimeChanged(id: UUID) {
        val entry = entries[id] ?: return
        changed(id, ComponentChange.Replaced, entry.persistent)
    }

    fun bindRuntime(id: UUID, component: Component): ComponentBinding {
        val entry = entries.getValue(id)
        require(component.owner === owner && component.componentId == id)
        return ComponentBinding(entry, component as GeneratedAccess, runtimeOwned = true)
    }

    fun contains(entry: ComponentEntry) = entries[entry.id] === entry

    fun persistedComponentEnabled(id: UUID): Boolean =
        entries[id]?.let { it.persistedEnabled ?: it.enabled } == true

    fun persistedComponents(): Map<UUID, Any> {
        if (entries.isEmpty()) return emptyMap()
        return buildMap(entries.size) {
            for ((id, entry) in this@SceneComponentStore.entries) {
                if (entry.persistent) put(id, entry.saved)
            }
        }
    }

    fun unknownComponents(): Map<UUID, Any> {
        if (entries.isEmpty()) return emptyMap()
        return buildMap {
            for ((id, entry) in this@SceneComponentStore.entries) {
                if (entry.unknown) put(id, entry.persistedData ?: entry.data)
            }
        }
    }

    fun lifecycle(id: UUID): ComponentLifecycle? = entries[id]?.lifecycle

    val isolatesChildren: Boolean
        get() = entries.values.any { it.active && (it.data as? TemplateChildrenOwner)?.isolatesChildren == true }

    val isolatesChildrenWhenActive: Boolean
        get() = entries.values.any { it.enabled && (it.data as? TemplateChildrenOwner)?.isolatesChildren == true }

    private fun updateTemplateIsolation(wasIsolated: Boolean, failures: SceneFailures) {
        if (owner is SceneObject && wasIsolated != isolatesChildren) {
            owner.refreshChildrenActivity(failures)
        }
    }

    fun add(value: Any, id: UUID, enabled: Boolean, persistent: Boolean = true): UUID {
        require(owner.accepts(value, persistent)) {
            "Component ${value::class.simpleName} is unavailable on this owner"
        }
        if (ComponentRules.of(value.javaClass).isUnique) {
            require(entries.values.none { it.type == value::class }) {
                "Duplicate unique component ${value::class.simpleName} on owner"
            }
        }
        return insert(published(value), id, enabled, persistent, unknown = false)
    }

    fun restoreUnknown(value: Any, id: UUID) = insert(value, id, enabled = false, persistent = true, unknown = true)

    private fun insert(value: Any, id: UUID, enabled: Boolean, persistent: Boolean, unknown: Boolean): UUID =
        owner.scene.mutate {
            checkAttached()
            require(id !in entries) { "Duplicate component ID: $id" }
            val wasIsolated = isolatesChildren
            val entry = ComponentEntry(owner, id, this, value, enabled, persistent, unknown)
            if (value is Component && value is GeneratedAccess) entry.bind(value)
            entries[id] = entry
            val failures = SceneFailures()
            val batch = owner.scene.extensionOrNull<ComponentLoad>()
            if (value is Component || value is NodeScriptComponent) {
                if (persistent && owner is SceneObject && owner.scene.context.runsLifecycles) {
                    owner.scene.extension(::SceneWorldState).track(entry)
                }
                batch?.stage(entry)
            }
            val authored = persistent && defaults?.containsKey(id) != true
            changed(id, ComponentChange.Added, authored)
            if (!entry.waitingForLoad && failures.capture { entry.attach() }) entry.refresh(owner.isActive, failures)
            updateTemplateIsolation(wasIsolated, failures)
            try {
                failures.throwIfAny()
            } catch (exception: Exception) {
                val isolatedOnRollback = isolatesChildren
                entries.remove(id)
                changed(id, ComponentChange.Removed, authored)
                entry.finish(failures)
                updateTemplateIsolation(isolatedOnRollback, failures)
                failures.throwIfAny()
            }
            if (persistent && enabled && owner is SceneObject && value is ChildOf) {
                owner.scene.defer { SceneConstraintSolver.onConstraintMutated(owner) }
            }
            id
        }

    fun set(id: UUID, value: Any, persist: Boolean = true) {
        checkAttached()
        val entry = requireNotNull(entries[id]) { "Unknown component $id" }
        require(value::class == entry.type)
        if (value is Component && value !== entry.data) value.requireDetached()
        val binding = entry.binding
        if (binding != null) {
            binding.replace(value as GeneratedAccess)
        } else replaceUnbound(entry, value, persist)
    }

    private fun replaceUnbound(entry: ComponentEntry, value: Any, persist: Boolean) = owner.scene.mutate {
        val id = entry.id
        if (entry.unknown && !persist) return@mutate
        val previous = entry.saved
        val next = published(value)
        val persisted = if (persist) next else previous
        val persistedChanged = entry.persistent && previous != persisted
        entry.persistedData = if (entry.persistent && persisted != next) snapshotValue(persisted) else null
        val applied = applyValue(id, entry, next, bumpSceneRevision = persistedChanged)
        if (!applied && persistedChanged) changed(id, ComponentChange.Replaced, true)
        if (entry.persistent && persist && (applied || persistedChanged) && owner is SceneObject && value is ChildOf) {
            owner.scene.defer { SceneConstraintSolver.onConstraintMutated(owner) }
        }
    }

    fun publishFields(entry: ComponentEntry, change: ComponentChange) {
        owner.scene.defer {
            if (contains(entry)) owner.scene.mutate {
                notifyValueChange(entry, isolatesChildren, entry.persistent, change)
            }
        }
    }

    private fun applyValue(id: UUID, entry: ComponentEntry, value: Any, bumpSceneRevision: Boolean): Boolean {
        val wasIsolated = isolatesChildren
        val current = entry.data

        val replaced = if (current is Updatable<*> && current.tryCanUpdate(value)) {
            if (!current.tryUpdate(value)) return false
            false
        } else {
            if (current == value) return false
            current != value
        }
        val failures = SceneFailures()
        if (replaced && (entry.lifecycle === current || current is Component)) {
            val wasEnabled = entry.enabled
            entry.finish(failures)
            entry.replaceUnbound(value)
            entry.enabled = wasEnabled
            changed(id, ComponentChange.Replaced, bumpSceneRevision)
            if (failures.capture { entry.attach() }) {
                entry.refresh(owner.isActive, failures)
            } else {
                entry.enabled = false
                entry.refresh(owner.isActive, failures)
            }
            updateTemplateIsolation(wasIsolated, failures)
            failures.throwIfAny()
            return true
        }
        if (replaced) entry.replaceInput(value)
        notifyValueChange(entry, wasIsolated, bumpSceneRevision)
        return true
    }

    private fun notifyValueChange(
        entry: ComponentEntry, wasIsolated: Boolean, bumpSceneRevision: Boolean,
        change: ComponentChange = ComponentChange.Replaced,
    ) {
        changed(entry.id, change, bumpSceneRevision)
        val failures = SceneFailures()
        if (!failures.capture { entry.lifecycle?.change(entry.data) }) {
            entry.enabled = false
            entry.refresh(owner.isActive, failures)
        } else if (entry.active) {
            failures.capture { owner.scene.context.onComponentChanged(entry, change) }
        }
        updateTemplateIsolation(wasIsolated, failures)
        failures.throwIfAny()
    }

    fun enabled(id: UUID): Boolean = entries[id]?.enabled == true

    fun setEnabled(id: UUID, enabled: Boolean, persist: Boolean = true) = owner.scene.mutate {
        checkAttached()
        val entry = requireNotNull(entries[id]) { "Unknown component $id" }
        val previous = entry.persistedEnabled ?: entry.enabled
        val bumpSceneRevision = entry.persistent && persist && previous != enabled
        entry.persistedEnabled = previous.takeIf { entry.persistent && !persist && it != enabled }
        if (entry.enabled == enabled) {
            if (bumpSceneRevision) changed(id, ComponentChange.Enabled(enabled), true)
            return@mutate
        }
        applyEnabled(id, entry, enabled, bumpSceneRevision)
        if (owner is SceneObject && entry.data is ChildOf && (persist || !enabled)) {
            owner.scene.defer { SceneConstraintSolver.onConstraintMutated(owner) }
        }
    }

    private fun applyEnabled(id: UUID, entry: ComponentEntry, enabled: Boolean, bumpSceneRevision: Boolean) {
        val wasIsolated = isolatesChildren
        entry.enabled = enabled
        val failures = SceneFailures()
        entry.refresh(owner.isActive, failures)
        updateTemplateIsolation(wasIsolated, failures)
        changed(id, ComponentChange.Enabled(enabled), bumpSceneRevision)
        failures.throwIfAny()
    }

    fun remove(id: UUID): Boolean = owner.scene.mutate {
        val failures = SceneFailures()
        removeInMutation(id, failures).also { failures.throwIfAny() }
    }

    internal fun removeInMutation(id: UUID, failures: SceneFailures): Boolean {
        checkAttached()
        val existing = entries.remove(id) ?: return false
        val wasIsolated = isolatesChildren
        existing.persistedData = null
        existing.persistedEnabled = null
        changed(id, ComponentChange.Removed, existing.persistent)
        existing.finish(failures)
        updateTemplateIsolation(wasIsolated, failures)
        if (owner is SceneObject && existing.data is ChildOf) {
            owner.scene.defer { SceneConstraintSolver.onConstraintMutated(owner) }
        }
        return true
    }

    fun refresh(failures: SceneFailures, active: Boolean) {
        val wasIsolated = isolatesChildren
        val ordered = if (active) entries.values else entries.values.toList().asReversed()
        ordered.forEach { entry -> entry.refresh(active, failures) }
        if (active) updateTemplateIsolation(wasIsolated, failures)
    }

    fun finish(failures: SceneFailures) {
        entries.values.toList().asReversed().forEach { entry ->
            entry.persistedData = null
            entry.persistedEnabled = null
            entry.finish(failures)
        }
        entries.clear()
        defaults = null
        removedDefaults = null
        snapshot = null
    }

    private fun snapshotValue(value: Any): Any =
        if (value is Updatable<*>) value.trySnapshot() else value

    private fun changed(id: UUID, change: ComponentChange, persistent: Boolean) {
        snapshot = null
        owner.scene.onChanged.post { SceneChangedEvent.Component(owner, id, change, persistent) }
    }

    private fun checkAttached() = check(!owner.isRemoved && !owner.scene.isClosed) { "Component owner has been removed" }
}
