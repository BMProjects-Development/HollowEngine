package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.api.schema.ComponentSchema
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

    fun persistentComponents(): Map<UUID, Any> {
        if (entries.isEmpty()) return emptyMap()
        return buildMap(entries.size) {
            for ((id, entry) in this@SceneComponentStore.entries) {
                if (entry.persistent) put(id, entry.data)
            }
        }
    }

    fun unknownComponents(): Map<UUID, Any> {
        if (entries.isEmpty()) return emptyMap()
        return buildMap {
            for ((id, entry) in this@SceneComponentStore.entries) {
                if (entry.unknown) put(id, entry.data)
            }
        }
    }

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
            val canonical = ComponentRegistry.canonicalType(value::class)
            require(entries.values.none { it.type == canonical }) {
                "Duplicate unique component ${value::class.simpleName} on owner"
            }
        }
        if (value is Component) value.requireDetached()
        val resolved = promoteForSide(value)
        return insert(published(resolved), id, enabled, persistent, unknown = false)
    }

    private fun promoteForSide(value: Any): Any {
        if (value !is Component || !owner.scene.context.runsLifecycles) return value
        val canonical = ComponentRegistry.canonicalType(value::class).java
        if (value.javaClass != canonical) return value
        val sided = ComponentRegistry.createRuntime(canonical, owner.scene.context.side) ?: return value
        require(canonical.isInstance(sided)) { "Runtime ${sided.javaClass.name} must extend ${canonical.name}" }
        require(value is GeneratedAccess && sided is GeneratedAccess) { "Missing component schema for ${canonical.name}" }
        val schema = requireNotNull(ComponentSchema.of(value))
        for (field in schema.fields) sided.heWrite(field.index, value.heRead(field.index))
        return sided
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
            if (value is Component) {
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
        require(ComponentRegistry.canonicalType(value::class) == entry.type)
        if (value is Component && value !== entry.data) value.requireDetached()
        val binding = entry.binding
        if (binding != null) {
            binding.replace(value as GeneratedAccess, persist)
            if (entry.persistent && persist && owner is SceneObject && entry.data is ChildOf) {
                owner.scene.defer { SceneConstraintSolver.onConstraintMutated(owner) }
            }
            return
        }
        replaceUnbound(entry, value, persist)
    }

    private fun replaceUnbound(entry: ComponentEntry, value: Any, persist: Boolean) = owner.scene.mutate {
        val id = entry.id
        if (entry.unknown && !persist) return@mutate
        val next = published(value)
        val current = entry.data
        if (current == next) return@mutate
        val wasIsolated = isolatesChildren
        val failures = SceneFailures()
        val bumpRevision = entry.persistent && persist
        if (current is Component) {
            val wasEnabled = entry.enabled
            entry.finish(failures)
            entry.replaceUnbound(next)
            entry.enabled = wasEnabled
            changed(id, ComponentChange.Replaced, bumpRevision)
            if (failures.capture { entry.attach() }) {
                entry.refresh(owner.isActive, failures)
            } else {
                entry.enabled = false
                entry.refresh(owner.isActive, failures)
            }
            updateTemplateIsolation(wasIsolated, failures)
            failures.throwIfAny()
            return@mutate
        }
        entry.replaceInput(next)
        notifyValueChange(entry, wasIsolated, bumpRevision)
    }

    fun publishFields(entry: ComponentEntry, change: ComponentChange, persistent: Boolean = entry.persistent) {
        owner.scene.defer {
            if (contains(entry)) owner.scene.mutate {
                notifyValueChange(entry, isolatesChildren, persistent, change)
            }
        }
    }

    private fun notifyValueChange(
        entry: ComponentEntry, wasIsolated: Boolean, bumpSceneRevision: Boolean,
        change: ComponentChange = ComponentChange.Replaced,
    ) {
        changed(entry.id, change, bumpSceneRevision)
        val failures = SceneFailures()
        if (!failures.capture {
            if (entry.active && change is ComponentChange.Properties) {
                entry.component?.notifyChanged(change.paths)
            }
        }) {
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
        if (entry.enabled == enabled) return@mutate
        applyEnabled(id, entry, enabled, entry.persistent && persist)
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
        entries.values.toList().asReversed().forEach { entry -> entry.finish(failures) }
        entries.clear()
        defaults = null
        removedDefaults = null
        snapshot = null
    }

    private fun changed(id: UUID, change: ComponentChange, persistent: Boolean) {
        snapshot = null
        owner.scene.onChanged.post { SceneChangedEvent.Component(owner, id, change, persistent) }
    }

    private fun checkAttached() = check(!owner.isRemoved && !owner.scene.isClosed) { "Component owner has been removed" }
}
