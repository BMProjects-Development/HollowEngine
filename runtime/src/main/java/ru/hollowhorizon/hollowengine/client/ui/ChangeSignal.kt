package ru.hollowhorizon.hollowengine.client.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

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
