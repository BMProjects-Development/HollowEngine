package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.api.schema.*

/** Binds a schema tree to its entry. Only the entry owns the root and its publication. */
internal class ComponentBinding(
    val entry: ComponentEntry,
    initial: GeneratedAccess,
    private val runtimeOwned: Boolean = false,
) {
    val id get() = entry.id
    private val store get() = entry.store
    private val root = SchemaPath()
    private val liveComponent = initial.takeIf { it is Component }
    internal val isLive get() = liveComponent != null
    private val instance get() = liveComponent ?: entry.live
    private var editing = false

    init {
        attach(initial, root)
    }

    /** Runtime nodes keep their fields through asynchronous stop handlers, then release the whole binding. */
    private fun validateOwner() {
        if (!runtimeOwned) entry.validate()
    }

    private fun checkWritable() {
        validateOwner()
        checkNotEditing()
    }

    private fun checkNotEditing() {
        check(!editing) { "Use the draft inside edit for component $id" }
    }

    fun input(): GeneratedAccess {
        entry.validate()
        return instance
    }

    private fun isolate(value: Any?): Any? =
        if (isLive && (value is Collection<*> || value is Map<*, *>)) value else owned(value)

    fun edit(block: (Any) -> Unit) {
        checkWritable()
        if (isLive) return block(instance)
        val before = instance
        val draft = SnapshotMode.DETACHED.node(before)
        editing = true
        try {
            block(draft)
        } finally {
            editing = false
        }
        entry.validate()
        check(instance === before) { "Component $id was replaced during edit" }
        replace(draft, null)
    }

    fun replaceInput(next: GeneratedAccess, saved: Any?) {
        checkNotEditing()
        replace(next, saved)
    }

    private fun replace(next: GeneratedAccess, saved: Any?) {
        val writes = mutableListOf<FieldWrite>()
        val keepRoot = collect(bindingOf(instance), next, writes)
        val newRoot = if (keepRoot) null else SnapshotMode.OWNED.node(next)
        val changed = newRoot != null || writes.isNotEmpty()
        if (!changed && saved == null) return
        val change = if (newRoot != null || writes.isEmpty()) ComponentChange.Replaced
        else ComponentChange.Properties(writes.mapTo(linkedSetOf(), FieldWrite::path))
        store.mutateBound(this, saved, change, changed) {
            if (newRoot != null) {
                val previous = instance
                attach(newRoot, root)
                entry.replaceInput(newRoot)
                invalidate(previous)
            } else {
                for (write in writes) apply(write)
            }
        }
    }

    private fun SchemaPath.change() = ComponentChange.Properties(setOf(this))

    private data class FieldWrite(val binding: LiveBinding, val index: Int, val value: Any?) {
        val path get() = binding.children[index]
    }

    private fun collect(
        binding: LiveBinding, next: GeneratedAccess,
        into: MutableList<FieldWrite>,
    ): Boolean {
        val start = into.size
        for (field in binding.schema.fields) {
            val old = binding.source.heRead(field.index)
            val value = next.heRead(field.index)
            if (old === value) continue
            if (old is GeneratedAccess && value is GeneratedAccess && old.javaClass == value.javaClass &&
                collect(bindingOf(old), value, into)
            ) continue
            if (old == value) continue
            if (!field.mutable && instance !is Component) {
                into.subList(start, into.size).clear()
                return false
            }
            into += FieldWrite(binding, field.index, isolate(value))
        }
        return true
    }

    private fun apply(write: FieldWrite) {
        val (binding, index, value) = write
        val before = binding.source.heRead(index)
        val path = write.path
        if (value is GeneratedAccess) attach(value, path)
        binding.source.heWrite(index, binding.manage(index, value))
        if (before is GeneratedAccess) invalidate(before)
    }

    private fun attach(value: GeneratedAccess, path: SchemaPath) {
        val schema = requireNotNull(ComponentSchema.of(value))
        val binding = LiveBinding(value, schema, path)
        value.heBind(binding)
        for (field in schema.fields) {
            val index = field.index
            val initial = value.heRead(index)
            val next = if (value is Component && initial is GeneratedData) owned(initial)
            else binding.manage(index, initial)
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
            check(valid) { "Replaced component property in $id" }
        }

        fun manage(index: Int, value: Any?): Any? {
            if (instance !is Component || (value !is Collection<*> && value !is Map<*, *>)) return value
            lateinit var container: Any
            val owner = CollectionOwner(
                validate = {
                    checkAccess()
                    check(source.heRead(index) === container) { "Replaced collection" }
                },
                changed = { store.publishFields(entry, children[index].change()) },
            )
            container = checkNotNull(owner.own(value))
            return container
        }

        override fun write(index: Int, value: Any?) {
            checkWritable()
            checkValid()
            if (source.heRead(index) == value) return
            val write = FieldWrite(this, index, isolate(value))
            store.mutateBound(this@ComponentBinding, null, write.path.change(), true) {
                apply(write)
            }
        }
    }
}
