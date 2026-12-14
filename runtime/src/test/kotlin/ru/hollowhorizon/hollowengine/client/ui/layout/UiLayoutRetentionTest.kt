package ru.hollowhorizon.hollowengine.client.ui.layout

import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.ui.BoxNode
import ru.hollowhorizon.hollowengine.client.ui.Modifier
import ru.hollowhorizon.hollowengine.client.ui.UiNode
import ru.hollowhorizon.hollowengine.client.ui.px
import ru.hollowhorizon.hollowengine.client.ui.scroll.ScrollbarOrientation
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollState
import ru.hollowhorizon.hollowengine.client.ui.scrollModifier
import ru.hollowhorizon.hollowengine.client.ui.size
import ru.hollowhorizon.hollowengine.client.ui.style.UiModifierResolver
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class UiLayoutRetentionTest {
    private fun box(width: Float, height: Float, extra: Modifier = Modifier): BoxNode =
        BoxNode(modifiers = listOf(Modifier.size(width.px, height.px).then(extra)))

    private fun attach(parent: UiNode, child: UiNode) {
        parent.children.add(child)
        child.layoutState.attachTo(parent)
    }

    @Test
    fun `a replacement frame drops the removed container and its scrollbar subtree`() {
        val pipeline = UiLayoutPipeline()
        val scrollState = UiScrollState()

        val root = box(300f, 200f)
        val scrollBox = box(100f, 100f, extra = scrollModifier(vertical = true, horizontal = false))
        val tallChild = box(80f, 400f)
        attach(scrollBox, tallChild)
        attach(root, scrollBox)
        UiModifierResolver().resolve(root)

        val initial = pipeline.compute(root, 300f, 200f, scrollState)
        val scrollbar = initial.scrollbars.getValue(scrollBox).single()
        assertEquals(ScrollbarOrientation.VERTICAL, scrollbar.orientation)
        assertSame(scrollBox, scrollbar.layoutState.parentNode)

        val replacement = box(300f, 200f)
        UiModifierResolver().resolve(replacement)
        val result = pipeline.compute(replacement, 300f, 200f, scrollState)
        for (removed in listOf(scrollBox, tallChild, scrollbar, scrollbar.thumb)) {
            assertFalse(removed in result.nodes)
            assertFalse(removed in result.traversalOrder)
        }
        assertFalse(scrollBox in result.scrollbars)
    }

    @Test
    fun `measurements are scoped to constraints, pipeline and layout revision`() {
        val cache = NodeMeasureCache()
        val first = UiLayoutPipeline()
        val second = UiLayoutPipeline()
        fun read(width: Float, revision: Long = 1L, pipeline: UiLayoutPipeline = first) =
            cache.get(revision, width, 100f, Float.NaN, Float.NaN, 0, pipeline.scrollbarReservesRevision)

        fun write(width: Float, size: LayoutSize, revision: Long = 1L) =
            cache.put(revision, width, 100f, Float.NaN, Float.NaN, 0, first.scrollbarReservesRevision, size)

        val narrow = LayoutSize(10f, 20f)
        val wide = LayoutSize(30f, 40f)
        write(100f, narrow)
        write(200f, wide)
        assertSame(narrow, read(100f))
        assertSame(wide, read(200f))
        assertNull(read(100f, pipeline = second))
        assertNull(read(100f, revision = 2L))

        write(100f, wide, revision = 2L)
        assertSame(wide, read(100f, revision = 2L))
        assertNull(read(200f, revision = 2L))
        assertNull(read(200f, revision = 1L))
    }
}
