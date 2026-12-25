package ru.hollowhorizon.hollowengine.client.ui.ide

import ru.hollowhorizon.hollowengine.client.ui.ide.remote.RemoteProjectAnalysis
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollOffset

internal enum class IdeNavigationDirection { BACK, FORWARD }

internal data class IdeNavigationPoint(
    val itemId: String,
    val filePath: String? = null,
    val caret: Int? = null,
    val scroll: UiScrollOffset? = null,
    val remote: RemoteSource? = null,
) {
    data class RemoteSource(val project: RemoteProjectAnalysis, val path: String, val readOnlyText: String? = null)

    fun sameLocation(other: IdeNavigationPoint): Boolean {
        if (caret != other.caret) return false
        if (remote != null && other.remote != null && remote.readOnlyText == null && other.remote.readOnlyText == null) {
            return remote.project === other.remote.project && remote.path == other.remote.path
        }
        return itemId == other.itemId
    }
}

/** Departure points in both directions. A normal navigation starts a new branch. */
internal class IdeNavigationHistory {
    private val back = ArrayDeque<IdeNavigationPoint>()
    private val forward = ArrayDeque<IdeNavigationPoint>()

    fun record(point: IdeNavigationPoint) {
        back.push(point)
        forward.clear()
    }

    fun target(direction: IdeNavigationDirection, current: IdeNavigationPoint?): IdeNavigationPoint? {
        val source = stack(direction)
        while (current != null && source.lastOrNull()?.sameLocation(current) == true) source.removeLast()
        return source.lastOrNull()
    }

    /** A failed or removed destination is skipped without inventing a forward/back entry. */
    fun complete(direction: IdeNavigationDirection, target: IdeNavigationPoint, current: IdeNavigationPoint?, restored: Boolean) {
        val source = stack(direction)
        if (source.lastOrNull() != target) return
        source.removeLast()
        if (restored && current != null) {
            val destination = if (direction == IdeNavigationDirection.BACK) forward else back
            destination.push(current)
        }
    }

    private fun stack(direction: IdeNavigationDirection) = if (direction == IdeNavigationDirection.BACK) back else forward

    private fun ArrayDeque<IdeNavigationPoint>.push(point: IdeNavigationPoint) {
        if (lastOrNull()?.sameLocation(point) == true) removeLast()
        addLast(point)
        if (size > 100) removeFirst()
    }
}
