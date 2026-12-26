package ru.hollowhorizon.hollowengine.client.ui.render

import ru.hollowhorizon.hollowengine.client.ui.UiColor
import ru.hollowhorizon.hollowengine.client.ui.UiMatrix4
import ru.hollowhorizon.hollowengine.client.ui.layout.ResolvedUiInsets
import kotlin.test.Test
import kotlin.test.assertEquals

class UiBorderEdgesTest {
    @Test
    fun isolatedBorderSamplesOnlyItsOwnStrip() {
        fun corners(edges: ResolvedUiInsets): Set<Pair<Float, Float>> {
            val points = mutableSetOf<Pair<Float, Float>>()
            UiTriangleBatch().appendLocalBorder(90f, 50f, 0f, edges, { x, y ->
                points.add(x to y)
                UiColor.White
            }, UiMatrix4.identity())
            return points
        }
        assertEquals(
            setOf(0f to 0f, 0f to 50f, 2f to 0f, 2f to 50f),
            corners(ResolvedUiInsets(2f, 0f, 0f, 0f)),
        )
        assertEquals(
            setOf(0f to 47f, 0f to 50f, 90f to 47f, 90f to 50f),
            corners(ResolvedUiInsets(0f, 0f, 0f, 3f)),
        )
    }
}
