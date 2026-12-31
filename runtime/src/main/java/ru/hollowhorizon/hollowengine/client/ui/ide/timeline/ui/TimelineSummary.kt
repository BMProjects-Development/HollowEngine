package ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui

import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.*

/** Folding affects layout only. Filters, visibility and inherited locks still apply to the keys. */
internal fun TrackGroup.summaryCurves(shown: TimelineTracks, includeLocked: Boolean): List<ChannelCurve> = buildList {
    fun visit(group: TrackGroup) {
        if (group !in shown.groups || !group.isVisible || !includeLocked && group.isLocked) return
        for (property in group.properties) {
            if (!property.isVisible || !includeLocked && property.isLocked) continue
            property.curves.filterTo(this) { it in shown.curves && it.isVisible }
        }
        group.children.forEach(::visit)
    }
    visit(this@summaryCurves)
}

internal fun TimelineRow.keyColumns(
    range: ClosedFloatingPointRange<Float>, driver: Keyframe?,
): List<List<Keyframe>> {
    val keys = groupCurves.flatMap { curve -> curve.keyframes.filter { it.time in range } }.sortedBy { it.time }
    val columns = ArrayList<MutableList<Keyframe>>()
    for (key in keys) {
        val column = columns.lastOrNull()
        if (column == null || key.time - column.first().time > ChannelCurve.KEY_TIME_EPSILON) {
            columns.add(mutableListOf(key))
        } else {
            column.add(key)
        }
    }
    if (driver != null) for (column in columns) {
        if (column.size > 1 && column.remove(driver)) column.add(0, driver)
    }
    return columns
}
