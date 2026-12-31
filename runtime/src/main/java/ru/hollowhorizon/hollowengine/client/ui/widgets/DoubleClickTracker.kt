package ru.hollowhorizon.hollowengine.client.ui.widgets

internal class DoubleClickTracker {
    private var lastKey: Any? = null
    private var lastPress = 0L

    fun isDoubleClick(key: Any): Boolean {
        val now = System.nanoTime()
        val repeated = key == lastKey && now - lastPress <= 350_000_000L
        lastKey = if (repeated) null else key
        lastPress = now
        return repeated
    }

    fun reset() {
        lastKey = null
    }
}
