package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.scripting.annotations.Attach
import java.util.UUID
import kotlin.reflect.KClass

interface ComponentOwner {
    val scene: Scene
    val isActive: Boolean
    val isRemoved: Boolean
    val components: Map<UUID, Any>
    fun component(id: UUID): Any?
    fun attach(value: Any, id: UUID = UUID.randomUUID(), enabled: Boolean = true): UUID
    fun setComponent(id: UUID, value: Any)
    fun componentEnabled(id: UUID): Boolean
    fun setComponentEnabled(id: UUID, enabled: Boolean)
    fun detach(id: UUID): Boolean
}

inline fun <reified T : Any> ComponentOwner.componentsOfType(): List<T> =
    components.values.filterIsInstance<T>()

private val componentOwnerTypes = object : ClassValue<Array<Class<*>>>() {
    override fun computeValue(type: Class<*>): Array<Class<*>> {
        val attach = type.getAnnotation(Attach::class.java) ?: return arrayOf(Any::class.java)
        return arrayOf(attach.value.java, *attach.additionalOwners.map { it.java }.toTypedArray())
    }
}

internal fun KClass<*>.acceptsComponentOwner(owner: Class<*>): Boolean =
    componentOwnerTypes.get(java).any { it.isAssignableFrom(owner) }

/** Used by the editor, loading, and direct attachment to validate the same owner constraint. */
fun ComponentOwner.accepts(value: Any): Boolean =
    value::class.acceptsComponentOwner(javaClass) && ComponentDescriptorRegistry.descriptorOrNull(value::class) != null

internal class SceneComponentStore(private val owner: ComponentOwner) {
    private class Entry(var data: Any, var lifecycle: ComponentLifecycle?, var enabled: Boolean) {
        var active = false

        fun refresh(owner: ComponentOwner, id: UUID, ownerActive: Boolean, failures: SceneFailures) {
            val next = enabled && ownerActive
            if (active == next) return
            active = next
            val context = owner.scene.context
            if (!next) {
                suspend(owner, id, context, failures)
            } else if (!failures.capture {
                lifecycle?.activate()
                context.onComponentStateChanged(owner, id, data, ComponentActivity.ACTIVE)
            }) {
                active = false
                enabled = false
                suspend(owner, id, context, failures)
            }
        }

        private fun suspend(owner: ComponentOwner, id: UUID, context: SceneContext, failures: SceneFailures) {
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

    fun lifecycle(id: UUID): ComponentLifecycle? = entries[id]?.lifecycle

    val isolatesChildren: Boolean
        get() = entries.values.any { it.active && (it.data as? TemplateChildrenOwner)?.isolatesChildren == true }

    private fun updateTemplateIsolation(wasIsolated: Boolean, failures: SceneFailures) {
        if (owner is SceneObject && wasIsolated != isolatesChildren) {
            owner.refreshChildrenActivity(failures)
        }
    }

    fun add(value: Any, id: UUID, enabled: Boolean): UUID {
        require(owner.accepts(value)) {
            "Component ${value::class.simpleName} is unavailable on this owner"
        }
        return insert(value, id, enabled)
    }

    fun restoreUnknown(value: Any, id: UUID) = insert(value, id, enabled = false)

    private fun insert(value: Any, id: UUID, enabled: Boolean): UUID = owner.scene.mutate {
        checkAttached()
        require(id !in entries) { "Duplicate component ID: $id" }
        val wasIsolated = isolatesChildren
        val entry = Entry(value, owner.scene.context.createLifecycle(owner, id, value), enabled)
        entries[id] = entry
        val failures = SceneFailures()
        changed()
        if (failures.capture { entry.lifecycle?.attach(owner, id) }) entry.refresh(owner, id, owner.isActive, failures)
        updateTemplateIsolation(wasIsolated, failures)
        try {
            failures.throwIfAny()
        } catch (exception: Exception) {
            val isolatedOnRollback = isolatesChildren
            entries.remove(id)
            changed()
            entry.finish(owner, id, failures)
            updateTemplateIsolation(isolatedOnRollback, failures)
            failures.throwIfAny()
        }
        id
    }

    fun set(id: UUID, value: Any) = owner.scene.mutate {
        checkAttached()
        val entry = requireNotNull(entries[id]) { "Unknown component $id" }
        require(value::class == entry.data::class)
        val wasIsolated = isolatesChildren
        val current = entry.data
        val replaced = if (current is Updatable<*> && current.tryCanUpdate(value)) {
            if (!current.tryUpdate(value)) return@mutate
            false
        } else {
            if (current == value) return@mutate
            true
        }
        val failures = SceneFailures()
        if (replaced && entry.lifecycle === current) {
            val wasEnabled = entry.enabled
            entry.finish(owner, id, failures)
            entry.data = value
            entry.lifecycle = owner.scene.context.createLifecycle(owner, id, value)
            entry.enabled = wasEnabled
            changed()
            if (failures.capture { entry.lifecycle?.attach(owner, id) }) {
                entry.refresh(owner, id, owner.isActive, failures)
            } else {
                entry.enabled = false
                entry.refresh(owner, id, owner.isActive, failures)
            }
            updateTemplateIsolation(wasIsolated, failures)
            failures.throwIfAny()
            return@mutate
        }
        if (replaced) entry.data = value
        changed()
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
    }

    fun enabled(id: UUID): Boolean = entries[id]?.enabled == true

    fun setEnabled(id: UUID, enabled: Boolean) = owner.scene.mutate {
        checkAttached()
        val entry = requireNotNull(entries[id]) { "Unknown component $id" }
        if (entry.enabled == enabled) return@mutate
        val wasIsolated = isolatesChildren
        entry.enabled = enabled
        val failures = SceneFailures()
        entry.refresh(owner, id, owner.isActive, failures)
        updateTemplateIsolation(wasIsolated, failures)
        changed()
        failures.throwIfAny()
    }

    fun remove(id: UUID): Boolean = owner.scene.mutate {
        val failures = SceneFailures()
        removeInMutation(id, failures).also { failures.throwIfAny() }
    }

    internal fun removeInMutation(id: UUID, failures: SceneFailures): Boolean {
        checkAttached()
        val wasIsolated = isolatesChildren
        val entry = entries.remove(id) ?: return false
        changed()
        entry.finish(owner, id, failures)
        updateTemplateIsolation(wasIsolated, failures)
        return true
    }

    fun refresh(failures: SceneFailures, active: Boolean) {
        val ordered = if (active) entries.entries else entries.entries.toList().asReversed()
        ordered.forEach { (id, entry) -> entry.refresh(owner, id, active, failures) }
    }

    fun finish(failures: SceneFailures) {
        entries.entries.toList().asReversed().forEach { (id, entry) -> entry.finish(owner, id, failures) }
        entries.clear()
        snapshot = null
    }

    private fun changed() {
        snapshot = null
        if (owner is SceneObject) owner.markBranchChanged() else owner.scene.markChanged()
    }

    private fun checkAttached() = check(!owner.isRemoved && !owner.scene.isClosed) { "Any owner has been removed" }
}
