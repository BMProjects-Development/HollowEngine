package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.api.schema.ComponentSchema
import ru.hollowhorizon.hollowengine.api.schema.GeneratedAccess
import ru.hollowhorizon.hollowengine.api.schema.GeneratedData
import ru.hollowhorizon.hollowengine.api.schema.SchemaBinding

/** Nested containers and element cells notify the owning schema field. Removing a branch invalidates its handles. */
internal class CollectionOwner(
    private val source: GeneratedAccess,
    private val fieldIndex: Int,
    private val validate: () -> Unit,
    private val onChanged: (Boolean) -> Unit,
) {
    private var attached = true

    fun checkWrite() {
        check(attached) { "Removed collection element" }
        validate()
    }

    fun changed(replicate: Boolean = true) = onChanged(replicate)

    private fun child() = CollectionOwner(source, fieldIndex, ::checkWrite, onChanged)

    private fun ownField(parent: GeneratedData, index: Int, value: Any?): Any? = when (value) {
        is Collection<*>, is Map<*, *> -> CollectionOwner(parent, index, ::checkWrite, onChanged).own(value)
        is GeneratedData -> own(value)
        else -> parent.heCopyField(index, value)
    }

    fun own(value: Any?): Any? = when (value) {
        is List<*> -> FieldList(child(), value)
        is Set<*> -> FieldSet(child(), value)
        is Map<*, *> -> FieldMap(child(), value)
        is GeneratedData -> {
            val owner = child()
            val copy = value.heCopy(value::heRead) as GeneratedData
            for (field in checkNotNull(ComponentSchema.of(copy)).fields) {
                val index = field.index
                copy.heWrite(index, owner.ownField(copy, index, copy.heRead(index)))
            }
            copy.heBind(ElementBinding(owner, copy))
            copy
        }

        else -> source.heCopyElement(fieldIndex, value)
    }

    fun release(value: Any?) {
        val scope = when (value) {
            is Container -> value.scope
            is GeneratedData -> (value.heBinding() as? ElementBinding)?.scope
            else -> null
        }
        scope?.attached = false
    }

    private interface Container {
        val scope: CollectionOwner
    }

    private class ElementBinding(
        override val scope: CollectionOwner,
        val value: GeneratedData,
    ) : SchemaBinding, Container {
        override fun markChanged(index: Int) {
            scope.checkWrite()
            scope.changed()
        }

        override fun write(index: Int, value: Any?, replicate: Boolean) {
            scope.checkWrite()
            val old = this.value.heRead(index)
            if (old == value) return
            val next = scope.ownField(this.value, index, value)
            scope.release(old)
            this.value.heWrite(index, next)
            scope.changed(replicate)
        }
    }

    private class FieldList(
        override val scope: CollectionOwner,
        initial: List<*>,
    ) : AbstractMutableList<Any?>(), Container {
        private val data = initial.mapTo(ArrayList(initial.size), scope::own)
        override val size get() = data.size
        override fun get(index: Int) = data[index]

        override fun add(index: Int, element: Any?) {
            scope.checkWrite()
            data.add(index, scope.own(element))
            modCount++
            scope.changed()
        }

        override fun removeAt(index: Int): Any? {
            scope.checkWrite()
            val removed = data.removeAt(index)
            modCount++
            scope.release(removed)
            scope.changed()
            return removed
        }

        override fun set(index: Int, element: Any?): Any? {
            scope.checkWrite()
            val previous = data[index]
            if (previous != element) {
                data[index] = scope.own(element)
                scope.release(previous)
                scope.changed()
            }
            return previous
        }
    }

    /** Schema validation restricts set elements and map keys to immutable values. */
    private class FieldSet(
        override val scope: CollectionOwner,
        initial: Set<*>,
    ) : AbstractMutableSet<Any?>(), Container {
        private val data = LinkedHashSet<Any?>(initial)
        override val size get() = data.size
        override fun contains(element: Any?) = data.contains(element)
        override fun add(element: Any?): Boolean {
            scope.checkWrite()
            return data.add(element).also { if (it) scope.changed() }
        }

        override fun iterator(): MutableIterator<Any?> = object : MutableIterator<Any?> {
            private val source = data.iterator()
            override fun hasNext() = source.hasNext()
            override fun next() = source.next()
            override fun remove() {
                scope.checkWrite()
                source.remove()
                scope.changed()
            }
        }
    }

    private class FieldMap(
        override val scope: CollectionOwner,
        initial: Map<*, *>,
    ) : AbstractMutableMap<Any?, Any?>(), Container {
        private val data = linkedMapOf<Any?, Any?>().apply {
            for ((key, item) in initial) put(key, scope.own(item))
        }

        override fun containsKey(key: Any?) = data.containsKey(key)
        override fun get(key: Any?) = data[key]
        override fun put(key: Any?, value: Any?): Any? {
            scope.checkWrite()
            val previous = data[key]
            if (!data.containsKey(key) || previous != value) {
                data[key] = scope.own(value)
                scope.release(previous)
                scope.changed()
            }
            return previous
        }

        override val entries: MutableSet<MutableMap.MutableEntry<Any?, Any?>> =
            object : AbstractMutableSet<MutableMap.MutableEntry<Any?, Any?>>() {
                override val size get() = data.size
                override fun add(element: MutableMap.MutableEntry<Any?, Any?>): Boolean =
                    throw UnsupportedOperationException("Use put to insert map entries")

                override fun iterator(): MutableIterator<MutableMap.MutableEntry<Any?, Any?>> =
                    object : MutableIterator<MutableMap.MutableEntry<Any?, Any?>> {
                        private val source = data.entries.iterator()
                        private var current: MutableMap.MutableEntry<Any?, Any?>? = null
                        override fun hasNext() = source.hasNext()
                        override fun next(): MutableMap.MutableEntry<Any?, Any?> {
                            val entry = source.next()
                            current = entry
                            return object : MutableMap.MutableEntry<Any?, Any?> by entry {
                                override fun setValue(newValue: Any?): Any? {
                                    check(data.containsKey(key) && data[key] === value) { "Removed map entry" }
                                    return put(key, newValue)
                                }

                                override fun equals(other: Any?) = entry == other
                                override fun hashCode() = entry.hashCode()
                                override fun toString() = entry.toString()
                            }
                        }

                        override fun remove() {
                            scope.checkWrite()
                            val entry = checkNotNull(current)
                            source.remove()
                            current = null
                            scope.release(entry.value)
                            scope.changed()
                        }
                    }
            }
    }
}
