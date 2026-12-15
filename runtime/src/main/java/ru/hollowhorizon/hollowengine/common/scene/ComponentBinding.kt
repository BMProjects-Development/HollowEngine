package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.api.schema.*

internal class ComponentBinding(
    private val entry: ComponentEntry,
    private val component: Component,
    private val runtimeOwned: Boolean = false,
) {
    private val instance = component as GeneratedAccess
    private val store get() = entry.store

    init {
        attach(instance, SchemaPath())
    }

    /** Runtime nodes keep their fields through asynchronous stop handlers, then release the whole binding. */
    private fun validateOwner() {
        if (!runtimeOwned) entry.validate()
    }

    fun replace(next: GeneratedAccess, replicate: Boolean) {
        validate { next }
        val writes = mutableListOf<FieldWrite>()
        collect(bindingOf(instance), next, writes)
        if (writes.isEmpty()) return
        writes.forEach(::apply)
        val change = ComponentChange.Properties(writes.mapTo(linkedSetOf(), FieldWrite::path))
        store.publishFields(entry, component, change, replicate)
    }

    private fun SchemaPath.change() = ComponentChange.Properties(setOf(this))

    private inline fun validate(proposed: () -> GeneratedAccess) {
        if (component !is ComponentValidation) return
        val node = component.sceneObject ?: return
        if (node.scene.extensionOrNull<ComponentLoad>() != null) return
        (proposed() as ComponentValidation).configurationProblem(node)?.let { throw IllegalArgumentException(it) }
    }

    private data class FieldWrite(val binding: LiveBinding, val index: Int, val value: Any?) {
        val path get() = binding.children[index]
    }

    private fun collect(
        binding: LiveBinding, next: GeneratedAccess,
        into: MutableList<FieldWrite>,
    ) {
        for (field in binding.schema.fields) {
            val old = binding.source.heRead(field.index)
            val value = next.heRead(field.index)
            if (old === value) continue
            if (old is GeneratedAccess && value is GeneratedAccess && old.javaClass == value.javaClass) {
                collect(bindingOf(old), value, into)
                continue
            }
            if (old == value) continue
            into += FieldWrite(binding, field.index, value)
        }
    }

    private fun apply(write: FieldWrite) {
        val (binding, index, input) = write
        val value = binding.manage(index, input)
        val before = binding.source.heRead(index)
        val path = write.path
        if (value is GeneratedAccess) attach(value, path)
        binding.source.heWrite(index, value)
        if (before is GeneratedAccess) invalidate(before)
    }

    private fun attach(value: GeneratedAccess, path: SchemaPath) {
        val schema = requireNotNull(ComponentSchema.of(value))
        val binding = LiveBinding(value, schema, path)
        value.heBind(binding)
        for (field in schema.fields) {
            val index = field.index
            val initial = value.heRead(index)
            val next = binding.manage(index, initial)
            if (next !== initial) value.heWrite(index, next)
            if (next is GeneratedAccess) attach(next, binding.children[index])
        }
    }

    fun release() = invalidate(instance)

    private fun invalidate(value: GeneratedAccess) {
        val binding = bindingOf(value)
        binding.valid = false
        for (field in binding.schema.fields) {
            val child = value.heRead(field.index)
            if (child is GeneratedAccess) invalidate(child)
        }
    }

    private fun bindingOf(source: GeneratedAccess) = source.heBinding() as LiveBinding

    private inner class LiveBinding(
        val source: GeneratedAccess, val schema: ComponentSchema, path: SchemaPath,
    ) : SchemaBinding {
        val children = schema.fields.map(path::child)
        var valid = true

        override fun checkAccess() {
            validateOwner()
            checkValid()
        }

        private fun checkValid() {
            check(valid) { "Replaced component property in ${entry.id}" }
        }

        fun manage(index: Int, value: Any?): Any? {
            if (value is GeneratedData) return value.heCopy(value::heRead)
            if (value !is Collection<*> && value !is Map<*, *>) {
                return source.heCopyField(index, value)
            }
            lateinit var container: Any
            val owner = CollectionOwner(
                source, index,
                validate = {
                    checkAccess()
                    check(source.heRead(index) === container) { "Replaced collection" }
                },
                onChanged = { replicate -> publish(index, replicate) },
            )
            container = checkNotNull(owner.own(value))
            return container
        }

        override fun write(index: Int, value: Any?, replicate: Boolean) {
            checkAccess()
            if (source.heRead(index) == value) return
            if (source === instance) validate {
                (component.cloneConfig() as GeneratedAccess).also { it.heWrite(index, value) }
            }
            apply(FieldWrite(this, index, value))
            publish(index, replicate)
        }

        override fun markChanged(index: Int) {
            checkAccess()
            publish(index, replicate = true)
        }

        private fun publish(index: Int, replicate: Boolean) {
            store.publishFields(entry, component, children[index].change(), replicate)
        }
    }
}
