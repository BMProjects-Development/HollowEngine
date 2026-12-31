package ru.hollowhorizon.hollowengine.client.ui.ide.timeline

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue

/** A tentative copy never enters the curves, history or autosave until it is placed. */
internal class KeyPlacement private constructor(
    private val timeline: TimelineController,
    val items: List<Item>,
    val anchor: Keyframe,
    val followsPointer: Boolean,
    private val withValues: Boolean,
) {
    class Item(val curve: ChannelCurve, val original: Keyframe, val bounds: ChannelBounds) {
        val copy = original.copy()
    }

    val focus = items.first { it.original === anchor }.copy

    private var offset by mutableFloatStateOf(0f)
    private var valueOffset by mutableFloatStateOf(0f)
    private val earliest = items.minOf { it.original.time }
    private val latest = items.maxOf { it.original.time }

    fun time(item: Item) = item.original.time + offset
    fun value(item: Item) = item.bounds.clamp(item.original.value + valueOffset)
    val time get() = anchor.time + offset

    val valid: Boolean get() = earliest + offset >= 0f && latest + offset <= timeline.workAreaEnd &&
        items.none { it.curve.keyAt(time(it)) != null }

    fun move(delta: Float, deltaValue: Float = 0f) {
        val max = timeline.workAreaEnd - latest
        if (max < -earliest) return
        offset = delta.coerceIn(-earliest, max)
        if (withValues) valueOffset = deltaValue
        for (item in items) {
            item.copy.time = time(item)
            item.copy.value = value(item)
        }
    }

    fun commit(): Boolean {
        if (!valid) return false
        for (item in items) {
            val property = timeline.propertyOf(item.original) ?: return false
            if (timeline.isLocked(property) || property.curveOf(item.original) !== item.curve) return false
        }
        timeline.edit(if (followsPointer) TimelineEdits.DUPLICATE_KEYS else TimelineEdits.CLONE_KEYS) {
            for (item in items) item.curve.keyframes.add(item.copy)
            items.map { it.curve }.distinct().forEach { it.sort() }
            timeline.select(items.map { it.copy }, additive = false)
        }
        return true
    }

    companion object {
        fun start(timeline: TimelineController, driver: Keyframe?, withValues: Boolean): KeyPlacement? {
            val keys = timeline.selectedKeyframes.toList().ifEmpty { listOfNotNull(driver) }
            val items = keys.mapNotNull { key ->
                val property = timeline.propertyOf(key) ?: return@mapNotNull null
                if (timeline.isLocked(property)) return@mapNotNull null
                val curve = property.curveOf(key) ?: return@mapNotNull null
                Item(curve, key, timeline.boundsOf(curve))
            }
            val anchor = items.firstOrNull { it.original === driver } ?: items.minByOrNull { it.original.time } ?: return null
            return KeyPlacement(timeline, items, anchor.original, driver == null, withValues)
        }
    }
}
