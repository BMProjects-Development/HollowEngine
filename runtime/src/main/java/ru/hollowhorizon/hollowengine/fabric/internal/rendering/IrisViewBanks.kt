package ru.hollowhorizon.hollowengine.fabric.internal.rendering

/** Scratch targets can be reused by sequential passes with matching dimensions. */
internal class IrisViewBanks<K : Any, B : AutoCloseable>(private val create: (K) -> B) {
    private val entries = mutableMapOf<K, Entry<B>>()

    private class Entry<B>(val value: B, var users: Int = 0)

    fun acquire(key: K): B {
        val entry = entries.getOrPut(key) { Entry(create(key)) }
        entry.users++
        return entry.value
    }

    fun release(key: K) {
        val entry = entries.getValue(key)
        if (--entry.users == 0) {
            entries.remove(key)
            entry.value.close()
        }
    }
}
