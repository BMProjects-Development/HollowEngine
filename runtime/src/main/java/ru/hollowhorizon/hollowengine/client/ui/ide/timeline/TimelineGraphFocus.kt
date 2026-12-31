package ru.hollowhorizon.hollowengine.client.ui.ide.timeline

import ru.hollowhorizon.hollowengine.common.animation.AnimCurve
import ru.hollowhorizon.hollowengine.common.animation.CurveInterpolation

private fun TimelineController.graphChannels(accept: (TrackGroup, ChannelCurve) -> Unit) {
    val shown = TimelineTracks(this, graph = true)
    fun visit(group: TrackGroup) {
        if (group !in shown.groups || !group.isVisible || group.isCollapsed && trackSearchQuery.isBlank()) return
        group.children.forEach(::visit)
        for (property in group.properties) {
            if (!property.isVisible) continue
            for (curve in property.curves) {
                if (curve !in shown.curves || !curve.isVisible || curve.keyframes.isEmpty()) continue
                accept(group, curve)
            }
        }
    }
    groups.forEach(::visit)
}

/** Start with a single scale unless specific channels were selected for comparison. */
internal fun TimelineController.focusGraphSelection() {
    val candidates = mutableListOf<ChannelCurve>()
    var related: ChannelCurve? = null
    var selected: ChannelCurve? = null
    graphChannels { group, curve ->
        candidates += curve
        if (group.isSelected && selected == null) selected = curve
        if (group.belongsToSelection && related == null) related = curve
    }
    val picked = selectedKeyframes.toSet()
    val fromKeys = if (picked.isEmpty()) emptyList() else candidates.filter { it.keyframes.any(picked::contains) }
    val keep = focusedCurves.filter { it in candidates }
    val next = fromKeys.ifEmpty { keep }.ifEmpty {
        listOfNotNull(selected ?: related ?: candidates.firstOrNull { it in targetTracks } ?: candidates.firstOrNull())
    }
    graphOverview = false
    focusedCurves.clear()
    focusedCurves.addAll(next)
    frameCurves()
}

internal fun TimelineController.showAllCurves() {
    graphOverview = true
    focusedCurves.clear()
    targetTracks.clear()
    frameCurves()
}

internal fun TimelineController.fitGraph(defaultSpan: Float) {
    var low = Float.POSITIVE_INFINITY
    var high = Float.NEGATIVE_INFINITY
    fun include(value: Float) {
        if (!value.isFinite()) return
        low = minOf(low, value)
        high = maxOf(high, value)
    }
    graphChannels { _, curve ->
        if (focusedCurves.isNotEmpty() && !isFocused(curve)) return@graphChannels
        val keys = curve.ordered()
        for ((index, key) in keys.withIndex()) {
            include(key.value)
            if (index == keys.lastIndex || key.interpolation != CurveInterpolation.BEZIER) continue
            val next = keys[index + 1]
            val out = curve.tangentsAt(keys, index).outgoing
            val incoming = curve.tangentsAt(keys, index + 1).incoming
            val scale = AnimCurve.tangentScale(next.time - key.time, out.time.coerceAtLeast(0f), (-incoming.time).coerceAtLeast(0f))
            include(key.value + out.value * scale)
            include(next.value + incoming.value * scale)
        }
    }
    if (low > high) return curveAxis.glideTo(0f, defaultSpan)
    val span = if (high == low) 1f else high - low
    curveAxis.glideTo(low * 0.5f + high * 0.5f, (span * 1.4f).coerceAtLeast(0.001f))
}
