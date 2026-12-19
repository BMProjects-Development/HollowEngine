package ru.hollowhorizon.hollowengine.client.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlin.enums.EnumEntries

/**
 * Lightweight Compose invalidation signal for mutable non-snapshot state.
 */
class ChangeSignal {
    var version by mutableIntStateOf(0)
        private set

    fun markChanged() {
        version++
    }

    fun observe(): Int = version

    companion object {
        /** Combines two signals without hash collisions for `remember(...)` or draw keys. */
        fun combine(first: ChangeSignal, second: ChangeSignal): Long =
            (first.version.toLong() shl 32) or (second.version.toLong() and 0xFFFF_FFFFL)
    }
}

/** Each write gets a unique revision. Reading a subset subscribes Compose only to those channels. */
class ChangeChannels<E : Enum<E>>(channels: EnumEntries<E>) {
    private val latest = mutableIntStateOf(0)
    private val versions = Array(channels.size) { mutableIntStateOf(0) }

    fun mark(vararg channels: E) {
        val revision = ++latest.intValue
        if (channels.isEmpty()) versions.forEach { it.intValue = revision }
        else channels.forEach { versions[it.ordinal].intValue = revision }
    }

    fun observe(vararg channels: E): Int =
        if (channels.isEmpty()) latest.intValue else channels.maxOf { versions[it.ordinal].intValue }
}
