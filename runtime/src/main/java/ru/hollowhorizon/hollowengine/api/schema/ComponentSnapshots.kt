package ru.hollowhorizon.hollowengine.api.schema

import java.util.Collections
import ru.hollowhorizon.hollowengine.common.scene.ComponentValue

/** Snapshot schema-owned nodes and standard collection containers without a serialization round trip. */
internal fun detached(value: Any?): Any? = when (value) {
    is GeneratedAccess -> value.heCopy { detached(value.heRead(it)) }
    is List<*> -> value.mapTo(ArrayList(value.size), ::detached)
    is Set<*> -> value.mapTo(LinkedHashSet(value.size), ::detached)
    is Map<*, *> -> value.entries.associateTo(LinkedHashMap()) { detached(it.key) to detached(it.value) }
    is Array<*> -> copyArray(value, ::detached)
    is FloatArray -> value.copyOf()
    is DoubleArray -> value.copyOf()
    is ByteArray -> value.copyOf()
    is ShortArray -> value.copyOf()
    is IntArray -> value.copyOf()
    is LongArray -> value.copyOf()
    is BooleanArray -> value.copyOf()
    is CharArray -> value.copyOf()
    else -> value
}

/** Components published by the store are immutable. Collections are edited on a private draft. */
internal fun published(value: Any): Any = if (value is GeneratedAccess) freeze(value) else value

/** Container ownership is isolated before an instance is bound to the scene. */
internal fun owned(value: Any?): Any? = when (value) {
    is GeneratedAccess -> value.heCopy { owned(value.heRead(it)) }
    is List<*>, is Set<*>, is Map<*, *>, is Array<*> -> freezeField(value)
    else -> detached(value)
}

private fun freeze(value: GeneratedAccess): Any {
    val binding = value.heBinding()
    if (binding is PublishedBinding) return value
    val schema = requireNotNull(ComponentSchema.of(value))
    val fields = schema.fields.map { field ->
        freezeField(value.heRead(field.index))
    }
    val needsBinding = schema.fields.any { it.mutable } || fields.any { it != null && it.javaClass.isArray }
    if (!needsBinding && binding == null && fields.indices.all { fields[it] === value.heRead(it) }) return value
    val copy = value.heCopy(fields::get) as GeneratedAccess
    if (needsBinding) copy.heBind(PublishedBinding)
    return copy
}

private fun freezeField(value: Any?): Any? = when (value) {
    is GeneratedAccess -> freeze(value)
    is List<*> -> Collections.unmodifiableList(value.map(::freezeField))
    is Set<*> -> Collections.unmodifiableSet(value.mapTo(LinkedHashSet(), ::freezeField))
    is Map<*, *> -> Collections.unmodifiableMap(value.entries.associate { freezeField(it.key) to freezeField(it.value) })
    is Array<*> -> copyArray(value, ::freezeField)
    else -> detached(value)
}

@Suppress("UNCHECKED_CAST")
private fun copyArray(value: Array<*>, copy: (Any?) -> Any?): Array<*> =
    (value.copyOf() as Array<Any?>).also { result ->
        for (index in result.indices) result[index] = copy(value[index])
    }

private object PublishedBinding : SchemaBinding {
    override fun read(value: ComponentValue<*>): Any? {
        val exact = value.exact
        return if (exact != null && exact.javaClass.isArray) detached(exact) else exact
    }
    override fun write(index: Int, value: Any?, immediate: Boolean, persist: Boolean) = readOnly()
    override fun edit(block: (Any) -> Unit, immediate: Boolean) = readOnly()
    private fun readOnly(): Nothing = error("Published component is read-only. Use componentRef().live or edit.")
}
