package ru.hollowhorizon.hollowengine.common.scene

import java.util.UUID
import kotlinx.coroutines.cancel
import ru.hollowhorizon.hollowengine.api.schema.ComponentSchema
import ru.hollowhorizon.hollowengine.api.schema.GeneratedAccess
import ru.hollowhorizon.hollowengine.common.events.factory.post
import ru.hollowhorizon.hollowengine.common.scripting.nodes.ClientNodeBinding
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeScript

internal class SceneComponentStore(private val owner: ComponentOwner) {
    var defaults: MutableMap<UUID, ComponentDefinition>? = null
    var removedDefaults: MutableSet<UUID>? = null
    private val entries = linkedMapOf<UUID, ComponentEntry>()
    var childScope: SceneScope? = null
        private set

    private var localIds: MutableSet<UUID>? = null
    private var snapshot: Map<UUID, Any>? = null
    val components: Map<UUID, Any>
        get() = snapshot ?: buildMap(entries.size) {
            for ((id, entry) in this@SceneComponentStore.entries) put(id, entry.data)
        }.also { snapshot = it }

    fun component(id: UUID): Any? = entries[id]?.data

    fun entry(id: UUID): ComponentEntry? = entries[id]

    fun runtimeChanged(id: UUID) {
        if (id in entries) changed(id, ComponentChange.Replaced, true)
    }

    fun bindRuntime(id: UUID, component: Component): ComponentBinding {
        val entry = entries.getValue(id)
        require(component.owner === owner && component.componentId == id)
        return ComponentBinding(entry, component, runtimeOwned = true)
    }

    fun contains(entry: ComponentEntry) = entries[entry.id] === entry

    fun isLocal(id: UUID): Boolean = localIds?.contains(id) == true

    fun unknownComponents(): Map<UUID, Any> {
        if (entries.isEmpty()) return emptyMap()
        return buildMap {
            for ((id, entry) in this@SceneComponentStore.entries) {
                if (entry.unknown) put(id, entry.data)
            }
        }
    }

    val isolatesChildren: Boolean
        get() = if (owner.scene.context is ComponentDocument) owner.isActive && isolatesChildrenWhenActive
        else entries.values.any { it.active && (it.data as? TemplateChildrenOwner)?.isolatesChildren == true }

    val isolatesChildrenWhenActive: Boolean
        get() = entries.values.any { entry ->
            entry.enabled && when (val value = entry.data) {
                is TemplateChildrenOwner -> value.isolatesChildren
                is ComponentConfig -> value.isType<TemplateChildrenOwner>()
                else -> false
            }
        }

    private fun publishScope(next: SceneScope?, failures: SceneFailures) {
        childScope = next
        if (owner is SceneObject) owner.refreshChildScopes(failures)
    }

    private fun updateTemplateIsolation(wasIsolated: Boolean, failures: SceneFailures) {
        if (owner is SceneObject && wasIsolated != isolatesChildren) {
            owner.refreshChildrenActivity(failures)
        }
    }

    private fun updateScope(value: Any, failures: SceneFailures) {
        if (!owner.scene.context.runsLifecycles && value !is SceneScope) return
        val dependencies = owner.scene.dependencies
        val recursive = dependencies.affectsChildren(value.javaClass)
        if (!recursive && !dependencies.affectsOwner(value.javaClass)) return
        val batch = owner.scene.extensionOrNull<ComponentLoad>()
        if (batch != null && owner.scene.context.runsLifecycles) batch.scopeChanged(owner, recursive)
        else owner.refreshComponentScope(failures, recursive)
    }

    fun add(value: Any, id: UUID, enabled: Boolean, local: Boolean = false): UUID {
        if (value is ComponentConfig && value.type.factory != null && owner.scene.canRun(value.type, local)) {
            owner.attachmentProblem(value, local)?.let { throw IllegalArgumentException(it) }
            require(id !in entries) { "Duplicate component ID: $id" }
            val instance = value.type.create(owner, id)
            try {
                value.type.codec.restore(instance, value.encode(enabled).getCompound("data"))
                return add(instance, id, enabled, local)
            } catch (failure: Throwable) {
                if (instance is NodeScript) instance.binding.scope.cancel()
                throw failure
            }
        }
        require(value is Component || value is ComponentConfig && (owner.scene.context is ComponentDocument || value.type.factory != null))
        owner.attachmentProblem(value, local)?.let { throw IllegalArgumentException(it) }
        (value as? Component)?.requireDetached()
        return insert(promoteForSide(value), id, enabled, local, unknown = false)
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

    fun restoreUnknown(value: Any, id: UUID) = insert(value, id, enabled = false, local = false, unknown = true)

    private fun insert(value: Any, id: UUID, enabled: Boolean, local: Boolean, unknown: Boolean): UUID =
        owner.scene.mutate {
            checkAttached()
            require(id !in entries) { "Duplicate component ID: $id" }
            val wasIsolated = isolatesChildren
            val entry = ComponentEntry(owner, id, this, value, enabled, unknown)
            if (local) {
                val ids = localIds ?: HashSet<UUID>().also { localIds = it }
                ids.add(id)
            }
            entries[id] = entry
            owner.scene.dependencies.observe(value.componentClass)
            val failures = SceneFailures()
            val batch = if (owner.scene.context.runsLifecycles) owner.scene.extensionOrNull<ComponentLoad>() else null
            if (value is Component) {
                if (owner.scene.context.runsLifecycles) {
                    owner.scene.extension(::SceneWorldState).track(entry)
                }
                batch?.stage(entry)
            }
            val authored = !local && defaults?.containsKey(id) != true
            changed(id, ComponentChange.Added, authored)
            if (value is SceneScope) publishScope(value, failures)
            if (!entry.waitingForLoad && failures.capture { entry.attach() }) entry.refresh(owner.isActive, failures)
            updateScope(value, failures)
            updateTemplateIsolation(wasIsolated, failures)
            try {
                failures.throwIfAny()
            } catch (exception: Exception) {
                val isolatedOnRollback = isolatesChildren
                entries.remove(id)
                localIds?.remove(id)
                changed(id, ComponentChange.Removed, authored)
                if (value is SceneScope) publishScope(null, failures)
                entry.finish(failures)
                updateScope(value, failures)
                updateTemplateIsolation(isolatedOnRollback, failures)
                failures.throwIfAny()
            }
            if (enabled && owner is SceneObject && value is ChildOf) {
                owner.scene.defer { SceneConstraintSolver.onConstraintMutated(owner) }
            }
            id
        }

    /** Swap the type and its binding together, retaining order, locality and prefab ownership. */
    fun replaceInstance(id: UUID, previous: Component, next: Component) = owner.scene.mutate {
        checkAttached()
        val old = entries.getValue(id)
        check(old.data === previous && !old.waitingForLoad)
        val replacement = ComponentEntry(owner, id, this, next, old.enabled, unknown = false)
        val failures = SceneFailures()
        old.finish(failures)
        entries[id] = replacement
        owner.scene.dependencies.observe(next.javaClass)
        owner.scene.extension(::SceneWorldState).track(replacement)
        changed(id, ComponentChange.Replaced, !isLocal(id))
        if (failures.capture { replacement.attach() }) replacement.refresh(owner.isActive, failures)
        updateScope(next, failures)
        failures.throwIfAny()
    }

    fun set(id: UUID, value: Any, replicate: Boolean = true) {
        checkAttached()
        val entry = requireNotNull(entries[id]) { "Unknown component $id" }
        require(value is Component && entry.data is Component || value is ComponentConfig && entry.data is ComponentConfig)
        require(ComponentRegistry.canonicalType(value.componentClass.kotlin) == entry.type)
        if (value === entry.data) return
        if (value is ClientNodeBinding) (entry.data as ClientNodeBinding).fields = value.fields.copy()
        (value as? Component)?.requireDetached()
        val binding = entry.binding
        if (binding != null) {
            binding.replace(value as GeneratedAccess, replicate)
            return
        }
        owner.scene.mutate {
            val wasIsolated = isolatesChildren
            val failures = SceneFailures()
            entry.replaceUnbound(promoteForSide(value), failures)
            changed(id, ComponentChange.Replaced, replicate)
            if (value is SceneScope) publishScope(entry.data as SceneScope, failures)
            if (!failures.capture { entry.attach() }) entry.enabled = false
            entry.refresh(owner.isActive, failures)
            updateScope(value, failures)
            updateTemplateIsolation(wasIsolated, failures)
            failures.throwIfAny()
        }
    }

    fun publishFields(entry: ComponentEntry, source: Component, change: ComponentChange.Properties, replicate: Boolean) {
        owner.scene.defer {
            if (!contains(entry) || source.isDestroyed) return@defer
            owner.scene.mutate {
                changed(entry.id, change, replicate)
                val failures = SceneFailures()
                if (source.isActive && !failures.capture { source.notifyChanged(change.paths) }) {
                    entry.enabled = false
                    entry.refresh(owner.isActive, failures)
                } else if (entry.active) {
                    failures.capture { owner.scene.context.onComponentChanged(entry, change) }
                }
                if (replicate && owner is SceneObject && source is ChildOf) {
                    owner.scene.defer { SceneConstraintSolver.onConstraintMutated(owner) }
                }
                failures.throwIfAny()
            }
        }
    }

    fun enabled(id: UUID): Boolean = entries[id]?.enabled == true

    fun setEnabled(id: UUID, enabled: Boolean, replicate: Boolean = true) = owner.scene.mutate {
        checkAttached()
        val entry = requireNotNull(entries[id]) { "Unknown component $id" }
        if (entry.enabled == enabled) return@mutate
        applyEnabled(id, entry, enabled, replicate)
        if (owner is SceneObject && entry.data is ChildOf && (replicate || !enabled)) {
            owner.scene.defer { SceneConstraintSolver.onConstraintMutated(owner) }
        }
    }

    private fun applyEnabled(id: UUID, entry: ComponentEntry, enabled: Boolean, replicate: Boolean) {
        val wasIsolated = isolatesChildren
        entry.enabled = enabled
        val failures = SceneFailures()
        entry.refresh(owner.isActive, failures)
        updateScope(entry.data, failures)
        updateTemplateIsolation(wasIsolated, failures)
        changed(id, ComponentChange.Enabled(enabled), replicate)
        failures.throwIfAny()
    }

    fun remove(id: UUID): Boolean = owner.scene.mutate {
        val failures = SceneFailures()
        removeInMutation(id, failures).also { failures.throwIfAny() }
    }

    internal fun removeInMutation(id: UUID, failures: SceneFailures): Boolean {
        checkAttached()
        val wasIsolated = isolatesChildren
        val existing = entries.remove(id) ?: return false
        changed(id, ComponentChange.Removed, localIds?.remove(id) != true)
        if (existing.data is SceneScope) publishScope(null, failures)
        existing.finish(failures)
        updateScope(existing.data, failures)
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
        childScope = null
        localIds = null
        defaults = null
        removedDefaults = null
        snapshot = null
    }

    private fun changed(id: UUID, change: ComponentChange, replicate: Boolean) {
        if (change !is ComponentChange.Properties && change !is ComponentChange.Enabled) snapshot = null
        owner.scene.onChanged.post { SceneChangedEvent.Component(owner, id, change, replicate && !isLocal(id)) }
    }

    private fun checkAttached() = check(!owner.isRemoved && !owner.scene.isClosed) { "Component owner has been removed" }
}

internal fun ComponentOwner.refreshComponentScope(failures: SceneFailures, recursive: Boolean = true) {
    when (this) {
        is Scene -> {
            componentSet.refresh(failures, isActive)
            if (recursive) for (child in children) child.refreshComponentScope(failures)
        }
        is SceneObject -> {
            componentState?.refresh(failures, isActive)
            if (recursive) for (child in children) child.refreshComponentScope(failures)
        }
    }
}
