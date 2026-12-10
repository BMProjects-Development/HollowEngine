package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import java.util.UUID
import kotlin.reflect.KClass

interface ComponentOwner {
    val scene: Scene
    val isActive: Boolean
    val isRemoved: Boolean
    val components: Map<UUID, Any>
    fun component(id: UUID): Any?
    fun attach(
        value: Any,
        id: UUID = UUID.randomUUID(),
        enabled: Boolean = true,
        persistent: Boolean = true,
    ): UUID
    fun setComponent(id: UUID, value: Any, persist: Boolean = true)
    fun componentEnabled(id: UUID): Boolean
    fun setComponentEnabled(id: UUID, enabled: Boolean, persist: Boolean = true)
    fun detach(id: UUID): Boolean
}

inline fun <reified T : Any> ComponentOwner.componentsOfType(): List<T> =
    components.values.filterIsInstance<T>()

inline fun <reified T : Any> ComponentOwner.componentOfType(includeDisabled: Boolean = false): T? {
    for ((id, value) in components) {
        if (value is T && (includeDisabled || componentEnabled(id))) return value
    }
    return null
}

inline fun <reified T : Any> ComponentOwner.hasEnabledComponent(): Boolean = componentOfType<T>() != null

fun ComponentOwner.setUniqueComponent(value: Any, enabled: Boolean = true): UUID {
    val type = value::class
    val existing = components.entries.firstOrNull { (_, current) -> current::class == type }
    if (existing != null) {
        setComponent(existing.key, value)
        if (componentEnabled(existing.key) != enabled) setComponentEnabled(existing.key, enabled)
        return existing.key
    }
    return attach(value, enabled = enabled)
}

fun ComponentOwner.removeComponentOfType(type: KClass<*>): Boolean {
    var removed = false
    for ((id, value) in components.entries.toList()) {
        if (value::class == type && detach(id)) removed = true
    }
    return removed
}

inline fun <reified T : Any> ComponentOwner.removeComponentOfType(): Boolean = removeComponentOfType(T::class)

/** Used by the editor, loading, and direct attachment to validate the same owner constraint. */
fun ComponentOwner.accepts(value: Any, persistent: Boolean = true): Boolean =
    ComponentRules.of(value.javaClass).acceptsOwner(this) &&
        (!persistent || ComponentDescriptorRegistry.descriptorOrNull(value::class) != null)

/** Whether the editor's "Add component" menu may offer [descriptor] on this owner. */
fun ComponentOwner.canOfferInEditor(descriptor: ComponentDescriptor<*>): Boolean {
    val rules = descriptor.rules
    if (!rules.acceptsOwner(this)) return false
    if (rules.isUnique && components.values.any { it::class == descriptor.value }) return false
    return rules.requires.all { required -> components.values.any { required.java.isInstance(it) } }
}

internal class SceneComponentStore(private val owner: ComponentOwner) {
    private class Entry(
        var data: Any,
        var lifecycle: ComponentLifecycle?,
        var enabled: Boolean,
        val persistent: Boolean = true,
        val unknown: Boolean = false,
    ) {
        var persistedData: Any? = null
        var persistedEnabled: Boolean? = null
        var active = false

        fun refresh(
            owner: ComponentOwner,
            id: UUID,
            ownerActive: Boolean,
            failures: SceneFailures,
        ) {
            val next = enabled && ownerActive
            if (active == next) return
            active = next
            val context = owner.scene.context
            if (!next) {
                suspend(owner, id, context, failures)
            } else {
                owner.scene.trackActiveComponent(data::class, owner, id)
                if (!failures.capture {
                    lifecycle?.activate()
                    context.onComponentStateChanged(owner, id, data, ComponentActivity.ACTIVE)
                }) {
                    active = false
                    enabled = false
                    suspend(owner, id, context, failures)
                }
            }
        }

        private fun suspend(owner: ComponentOwner, id: UUID, context: SceneContext, failures: SceneFailures) {
            owner.scene.untrackActiveComponent(data::class, owner, id)
            failures.capture { lifecycle?.suspend() }
            failures.capture { context.onComponentStateChanged(owner, id, data, ComponentActivity.SUSPENDED) }
        }

        fun finish(owner: ComponentOwner, id: UUID, failures: SceneFailures) {
            refresh(owner, id, false, failures)
            failures.capture { lifecycle?.remove() }
            failures.capture { owner.scene.context.onComponentStateChanged(owner, id, data, ComponentActivity.REMOVED) }
        }
    }

    private val entries = linkedMapOf<UUID, Entry>()
    private var snapshot: Map<UUID, Any>? = null
    val components: Map<UUID, Any>
        get() = snapshot ?: buildMap(entries.size) {
            for ((id, entry) in this@SceneComponentStore.entries) put(id, entry.data)
        }.also { snapshot = it }

    fun component(id: UUID): Any? = entries[id]?.data

    fun isPersistent(id: UUID): Boolean = entries[id]?.persistent == true

    fun persistedComponent(id: UUID): Any? = entries[id]?.takeIf { it.persistent }?.let { it.persistedData ?: it.data }

    fun persistedComponentEnabled(id: UUID): Boolean =
        entries[id]?.let { it.persistedEnabled ?: it.enabled } == true

    fun persistedComponents(): Map<UUID, Any> {
        if (entries.isEmpty()) return emptyMap()
        return buildMap(entries.size) {
            for ((id, entry) in this@SceneComponentStore.entries) {
                if (entry.persistent) put(id, entry.persistedData ?: entry.data)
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
            require(entries.values.none { it.data::class == value::class }) {
                "Duplicate unique component ${value::class.simpleName} on owner"
            }
        }
        return insert(value, id, enabled, persistent, unknown = false)
    }

    fun restoreUnknown(value: Any, id: UUID) = insert(value, id, enabled = false, persistent = true, unknown = true)

    private fun insert(value: Any, id: UUID, enabled: Boolean, persistent: Boolean, unknown: Boolean): UUID =
        owner.scene.mutate {
            checkAttached()
            require(id !in entries) { "Duplicate component ID: $id" }
            val wasIsolated = isolatesChildren
            val entry = Entry(value,
                owner.scene.context.createLifecycle(owner, id, value), enabled, persistent, unknown)
            entries[id] = entry
            val failures = SceneFailures()
            changed(bumpSceneRevision = persistent)
            if (failures.capture { entry.lifecycle?.attach(owner, id) }) entry.refresh(owner, id, owner.isActive, failures)
            updateTemplateIsolation(wasIsolated, failures)
            try {
                failures.throwIfAny()
            } catch (exception: Exception) {
                val isolatedOnRollback = isolatesChildren
                entries.remove(id)
                changed(bumpSceneRevision = persistent)
                entry.finish(owner, id, failures)
                updateTemplateIsolation(isolatedOnRollback, failures)
                failures.throwIfAny()
            }
            if (persistent && enabled && owner is SceneObject && value is ChildOf) {
                owner.scene.defer { SceneConstraintSolver.onConstraintMutated(owner) }
            }
            id
        }

    fun set(id: UUID, value: Any, persist: Boolean = true) = owner.scene.mutate {
        checkAttached()
        val entry = requireNotNull(entries[id]) { "Unknown component $id" }
        require(value::class == entry.data::class)
        if (!entry.persistent) {
            applyValue(id, entry, value, bumpSceneRevision = false)
            return@mutate
        }
        if (persist) {
            val hadOverride = entry.persistedData != null
            val persistedChanged = !hadOverride || entry.persistedData != value
            entry.persistedData = null
            val applied = applyValue(id, entry, value, bumpSceneRevision = persistedChanged)
            if (!applied && hadOverride && persistedChanged) {
                changed(bumpSceneRevision = true)
            }
            if ((applied || persistedChanged) && owner is SceneObject && value is ChildOf) {
                owner.scene.defer { SceneConstraintSolver.onConstraintMutated(owner) }
            }
            return@mutate
        }
        if (entry.unknown) return@mutate
        if (entry.persistedData == null) entry.persistedData = snapshotValue(entry.data)
        if (value == entry.persistedData) entry.persistedData = null
        applyValue(id, entry, value, bumpSceneRevision = false)
    }

    private fun applyValue(id: UUID, entry: Entry, value: Any, bumpSceneRevision: Boolean): Boolean {
        val wasIsolated = isolatesChildren
        val current = entry.data
        val replaced = if (current is Updatable<*> && current.tryCanUpdate(value)) {
            if (!current.tryUpdate(value)) return false
            false
        } else {
            if (current == value) return false
            true
        }
        val failures = SceneFailures()
        if (replaced && entry.lifecycle === current) {
            val wasEnabled = entry.enabled
            entry.finish(owner, id, failures)
            entry.data = value
            entry.lifecycle = owner.scene.context.createLifecycle(owner, id, value)
            entry.enabled = wasEnabled
            changed(bumpSceneRevision)
            if (failures.capture { entry.lifecycle?.attach(owner, id) }) {
                entry.refresh(owner, id, owner.isActive, failures)
            } else {
                entry.enabled = false
                entry.refresh(owner, id, owner.isActive, failures)
            }
            updateTemplateIsolation(wasIsolated, failures)
            failures.throwIfAny()
            return true
        }
        if (replaced) entry.data = value
        changed(bumpSceneRevision)
        val updated = entry.data
        if (!failures.capture { entry.lifecycle?.change(updated) }) {
            entry.enabled = false
            entry.refresh(owner, id, owner.isActive, failures)
            updateTemplateIsolation(wasIsolated, failures)
            failures.throwIfAny()
        }
        if (entry.active) {
            failures.capture { owner.scene.context.onComponentChanged(owner, id, updated) }
            updateTemplateIsolation(wasIsolated, failures)
            failures.throwIfAny()
        } else {
            updateTemplateIsolation(wasIsolated, failures)
            failures.throwIfAny()
        }
        return true
    }

    fun enabled(id: UUID): Boolean = entries[id]?.enabled == true

    fun setEnabled(id: UUID, enabled: Boolean, persist: Boolean = true) = owner.scene.mutate {
        checkAttached()
        val entry = requireNotNull(entries[id]) { "Unknown component $id" }
        val bumpSceneRevision: Boolean
        if (!entry.persistent) {
            if (entry.enabled == enabled) return@mutate
            bumpSceneRevision = false
        } else if (persist) {
            val hadOverride = entry.persistedEnabled != null
            val persistedChanged = !hadOverride || entry.persistedEnabled != enabled
            entry.persistedEnabled = null
            if (entry.enabled == enabled) {
                if (hadOverride && persistedChanged) changed(bumpSceneRevision = true)
                return@mutate
            }
            bumpSceneRevision = persistedChanged
        } else {
            if (entry.persistedEnabled == null) entry.persistedEnabled = entry.enabled
            if (enabled == entry.persistedEnabled) entry.persistedEnabled = null
            if (entry.enabled == enabled) return@mutate
            bumpSceneRevision = false
        }
        val wasIsolated = isolatesChildren
        entry.enabled = enabled
        val failures = SceneFailures()
        entry.refresh(owner, id, owner.isActive, failures)
        updateTemplateIsolation(wasIsolated, failures)
        changed(bumpSceneRevision = bumpSceneRevision)
        failures.throwIfAny()
        if (persist && owner is SceneObject && entry.data is ChildOf) {
            owner.scene.defer { SceneConstraintSolver.onConstraintMutated(owner) }
        }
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
        changed(bumpSceneRevision = existing.persistent)
        existing.finish(owner, id, failures)
        updateTemplateIsolation(wasIsolated, failures)
        if (owner is SceneObject && existing.data is ChildOf) {
            owner.scene.defer { SceneConstraintSolver.onConstraintMutated(owner) }
        }
        return true
    }

    fun refresh(failures: SceneFailures, active: Boolean) {
        val wasIsolated = isolatesChildren
        val ordered = if (active) entries.entries else entries.entries.toList().asReversed()
        ordered.forEach { (id, entry) -> entry.refresh(owner, id, active, failures) }
        if (active) updateTemplateIsolation(wasIsolated, failures)
    }

    fun finish(failures: SceneFailures) {
        entries.entries.toList().asReversed().forEach { (id, entry) ->
            entry.persistedData = null
            entry.persistedEnabled = null
            entry.finish(owner, id, failures)
        }
        entries.clear()
        snapshot = null
    }

    private fun snapshotValue(value: Any): Any =
        if (value is Updatable<*>) value.trySnapshot() else value

    private fun changed(bumpSceneRevision: Boolean = true) {
        snapshot = null
        owner.scene.notifyChanged(
            kind = SceneChangedEvent.Kind.COMPONENT,
            persistent = bumpSceneRevision,
            node = owner as? SceneObject,
        )
    }

    private fun checkAttached() = check(!owner.isRemoved && !owner.scene.isClosed) { "Any owner has been removed" }
}

internal fun ComponentOwner.isComponentPersistent(id: UUID): Boolean = when (this) {
    is Scene -> isComponentPersistent(id)
    is SceneObject -> isComponentPersistent(id)
    else -> true
}

internal fun ComponentOwner.persistedComponent(id: UUID): Any? = when (this) {
    is Scene -> persistedComponent(id)
    is SceneObject -> persistedComponent(id)
    else -> component(id)
}

internal fun ComponentOwner.persistedComponentEnabled(id: UUID): Boolean = when (this) {
    is Scene -> persistedComponentEnabled(id)
    is SceneObject -> persistedComponentEnabled(id)
    else -> componentEnabled(id)
}

internal fun ComponentOwner.persistedComponents(): Map<UUID, Any> = when (this) {
    is Scene -> persistedComponents()
    is SceneObject -> persistedComponents()
    else -> components
}

internal fun ComponentOwner.componentLifecycle(id: UUID): ComponentLifecycle? = when (this) {
    is Scene -> componentLifecycle(id)
    is SceneObject -> componentLifecycle(id)
    else -> null
}
