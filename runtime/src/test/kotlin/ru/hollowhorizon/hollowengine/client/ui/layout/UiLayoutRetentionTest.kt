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
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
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
    fun `scrollbars are stored on container layout state rather than a pipeline cache`() {
        val pipeline = UiLayoutPipeline()
        val scrollState = UiScrollState()

        val root = box(300f, 200f)
        val scrollBox = box(100f, 100f, extra = scrollModifier(vertical = true, horizontal = false))
        val tallChild = box(80f, 400f)
        attach(scrollBox, tallChild)
        attach(root, scrollBox)
        UiModifierResolver().resolve(root)

        pipeline.compute(root, 300f, 200f, scrollState)

        val scrollbar = assertNotNull(scrollBox.layoutState.scrollbarOrNull(ScrollbarOrientation.VERTICAL))
        assertSame(scrollBox, scrollbar.layoutState.parentNode)
        assertNull(scrollBox.layoutState.scrollbarOrNull(ScrollbarOrientation.HORIZONTAL))

        val replacement = box(300f, 200f)
        UiModifierResolver().resolve(replacement)
        val result = pipeline.compute(replacement, 300f, 200f, scrollState)
        assertFalse(scrollBox in result.nodes)
        assertFalse(scrollbar in result.nodes)
    }

    @Test
    fun `NodeMeasureCache drops stale size references on revision change and isolates independent pipelines`() {
        val cache = NodeMeasureCache()
        val sizeA = LayoutSize(10f, 20f)
        val sizeB = LayoutSize(30f, 40f)
        cache.put(1L, 100f, 100f, Float.NaN, Float.NaN, 0, 1L, sizeA)
        cache.put(1L, 200f, 100f, Float.NaN, Float.NaN, 0, 1L, sizeB)
        assertSame(sizeA, cache.get(1L, 100f, 100f, Float.NaN, Float.NaN, 0, 1L))
        assertSame(sizeB, cache.get(1L, 200f, 100f, Float.NaN, Float.NaN, 0, 1L))

        assertNull(cache.get(1L, 100f, 100f, Float.NaN, Float.NaN, 0, 2L))

        val sizeC = LayoutSize(50f, 60f)
        cache.put(2L, 100f, 100f, Float.NaN, Float.NaN, 0, 2L, sizeC)
        assertSame(sizeC, cache.get(2L, 100f, 100f, Float.NaN, Float.NaN, 0, 2L))
        assertNull(cache.get(2L, 200f, 100f, Float.NaN, Float.NaN, 0, 1L))

        val sizesField = NodeMeasureCache::class.java.getDeclaredField("sizes").apply { isAccessible = true }
        val sizes = sizesField.get(cache) as Array<*>
        assertSame(sizeC, sizes[0])
        assertNull(sizes[1], "Stale slot must be nulled on layout revision reset")

        val pipelineA = UiLayoutPipeline()
        val pipelineB = UiLayoutPipeline()

        fun scrollTree(): UiNode {
            val r = box(200f, 200f)
            val s = box(100f, 100f, extra = scrollModifier(vertical = true, horizontal = false))
            val c = box(80f, 300f)
            attach(s, c)
            attach(r, s)
            UiModifierResolver().resolve(r)
            return r
        }

        pipelineA.compute(scrollTree(), 200f, 200f, UiScrollState())
        pipelineB.compute(scrollTree(), 200f, 200f, UiScrollState())

        val revField = UiLayoutPipeline::class.java.getDeclaredField("scrollbarReservesRevision").apply { isAccessible = true }
        val revA = revField.getLong(pipelineA)
        val revB = revField.getLong(pipelineB)
        assertNotEquals(revA, revB, "Independent layout pipelines must not share scrollbar reserve revision ids")
    }
}
