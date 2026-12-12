package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.api.schema.*

/** Writes stay private until the block succeeds, including writes through a nested reference. */
internal class ComponentDraft(val value: GeneratedAccess, val root: SchemaPath) {
    val writes = mutableSetOf<SchemaPath>()
    val snaps = mutableMapOf<SchemaPath, Any?>()
    private var snap = false

    fun run(immediate: Boolean, block: (Any) -> Unit): Any {
        bind(value, root)
        edit(value, immediate, block)
        return value
    }

    private fun edit(instance: Any, immediate: Boolean, block: (Any) -> Unit) {
        val previous = snap
        snap = previous || immediate
        try {
            block(instance)
        } finally {
            snap = previous
        }
    }

    private fun bind(instance: GeneratedAccess, path: SchemaPath) {
        val schema = requireNotNull(ComponentSchema.of(instance))
        instance.heBind(object : SchemaBinding {
            override fun read(value: ComponentValue<*>) = value.exact
            override fun edit(block: (Any) -> Unit, immediate: Boolean) = edit(instance, immediate, block)
            override fun write(index: Int, value: Any?, immediate: Boolean, persist: Boolean) {
                check(!persist) { "A draft property has no persisted state" }
                val key = path.child(schema, index)
                val next = detached(value)
                instance.heWrite(index, next)
                writes += key
                if (snap || immediate) {
                    snaps.keys.removeAll(key::contains)
                    snaps[key] = detached(next)
                }
                if (next is GeneratedAccess) bind(next, key)
            }
        })
        for (field in schema.fields) {
            val child = instance.heRead(field.index)
            if (child is GeneratedAccess) bind(child, path.child(schema, field.index))
        }
    }
}
