package ru.hollowhorizon.hollowengine.common.scripting.nodes

import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.common.data.DataKey
import ru.hollowhorizon.hollowengine.common.data.read
import ru.hollowhorizon.hollowengine.common.data.write
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** Storage for editor delegates, restored before dependent script initializers. */
internal class PersistedValue<T : Any>(
    private val key: DataKey<T>,
    private val default: () -> T,
    initialTag: CompoundTag? = null,
) : ReadWriteProperty<Any?, T> {
    private var value: T? = initialTag?.read(key)

    /** Whether this value was ever loaded or assigned, as opposed to merely falling back to [default]. */
    private var stored = value != null

    override fun getValue(thisRef: Any?, property: KProperty<*>): T = current()

    override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) = assign(value)

    fun current(): T = value ?: default().also { value = it }

    fun assign(value: T) {
        this.value = value
        stored = true
    }

    fun restore(tag: CompoundTag) {
        tag.read(key)?.let(::assign)
    }

    fun save(tag: CompoundTag) {
        if (stored) value?.let { tag.write(key, it) }
    }
}
