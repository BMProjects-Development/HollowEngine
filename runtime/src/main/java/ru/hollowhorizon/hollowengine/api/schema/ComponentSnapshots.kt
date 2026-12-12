package ru.hollowhorizon.hollowengine.api.schema

import ru.hollowhorizon.hollowengine.common.scene.ComponentValue
import java.util.*

internal fun detached(value: Any?): Any? = SnapshotMode.DETACHED.dynamic(value)
internal fun owned(value: Any?): Any? = SnapshotMode.OWNED.dynamic(value)
internal fun published(value: Any): Any = if (value is GeneratedAccess) SnapshotMode.PUBLISHED.node(value) else value

/** Generated code reads exact cells and invokes only the operations selected for their declared types. */
enum class SnapshotMode {
    DETACHED, OWNED, PUBLISHED;

    internal val elements get() = if (this == OWNED) PUBLISHED else this

    fun node(value: GeneratedAccess): GeneratedAccess =
        if (value !is GeneratedData || this == PUBLISHED && value.heBinding() === PublishedBinding) value else value.heSnapshot(this)

    fun nested(value: Any?): Any? = if (value == null) null else node(value as GeneratedAccess)

    fun reuse(value: GeneratedAccess): Boolean = this == PUBLISHED && value.heBinding() == null

    fun protect(value: GeneratedAccess): GeneratedAccess {
        if (this == PUBLISHED) value.heBind(PublishedBinding)
        return value
    }

    /** Erased API inputs and polymorphic fields in legacy specs. */
    fun dynamic(value: Any?): Any? = when (value) {
        is GeneratedAccess -> node(value)
        is List<*> -> dynamicList.copy(this, value)
        is Set<*> -> dynamicSet.copy(this, value)
        is Map<*, *> -> dynamicMap.copy(this, value)
        is Array<*> -> copyArray(value)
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

    @Suppress("UNCHECKED_CAST")
    private fun copyArray(value: Array<*>): Array<*> = (value.copyOf() as Array<Any?>).also { result ->
        for (index in result.indices) result[index] = elements.dynamic(value[index])
    }
}

/** The compiler builds one immutable operation per collection field at class initialization. */
fun interface SnapshotOperation {
    fun copy(mode: SnapshotMode, value: Any?): Any?
}

fun scalarSnapshot() = SnapshotOperation { _, value -> value }
fun nestedSnapshot() = SnapshotOperation(SnapshotMode::nested)
fun dynamicSnapshot() = SnapshotOperation(SnapshotMode::dynamic)

fun listSnapshot(element: SnapshotOperation) = SnapshotOperation { mode, value ->
    if (value == null) return@SnapshotOperation null
    val copy = (value as List<*>).map { element.copy(mode.elements, it) }
    if (mode == SnapshotMode.DETACHED) copy else Collections.unmodifiableList(copy)
}

fun setSnapshot(element: SnapshotOperation) = SnapshotOperation { mode, value ->
    if (value == null) return@SnapshotOperation null
    val copy = (value as Set<*>).mapTo(LinkedHashSet(value.size)) { element.copy(mode.elements, it) }
    if (mode == SnapshotMode.DETACHED) copy else Collections.unmodifiableSet(copy)
}

fun mapSnapshot(key: SnapshotOperation, item: SnapshotOperation) = SnapshotOperation { mode, value ->
    if (value == null) return@SnapshotOperation null
    val copy = LinkedHashMap<Any?, Any?>()
    for ((k, v) in value as Map<*, *>) copy[key.copy(mode.elements, k)] = item.copy(mode.elements, v)
    if (mode == SnapshotMode.DETACHED) copy else Collections.unmodifiableMap(copy)
}

private val dynamicList = listSnapshot(dynamicSnapshot())
private val dynamicSet = setSnapshot(dynamicSnapshot())
private val dynamicMap = mapSnapshot(dynamicSnapshot(), dynamicSnapshot())

private object PublishedBinding : SchemaBinding {
    override fun read(value: ComponentValue<*>): Any? {
        val exact = value.exact
        return if (exact != null && exact.javaClass.isArray) detached(exact) else exact
    }

    override fun write(index: Int, value: Any?, immediate: Boolean, persist: Boolean) = readOnly()
    override fun edit(block: (Any) -> Unit, immediate: Boolean) = readOnly()
    private fun readOnly(): Nothing = error("Published component is read-only. Use componentRef().live or edit.")
}
