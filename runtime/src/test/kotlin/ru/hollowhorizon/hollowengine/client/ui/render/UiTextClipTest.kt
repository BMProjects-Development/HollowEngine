package ru.hollowhorizon.hollowengine.client.ui.render

import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiLayoutPipeline
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollState
import ru.hollowhorizon.hollowengine.client.ui.style.UiModifierResolver
import ru.hollowhorizon.hollowengine.client.ui.style.compileHss
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdown
import ru.hollowhorizon.hollowengine.client.ui.style.UiTextOverflow
import ru.hollowhorizon.hollowengine.client.ui.text.UiTextRun
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UiTextClipTest {
    @Test
    fun `a long texture source label ends before the dropdown arrow`() {
        val styles = compileHss(checkNotNull(javaClass.getResource("/assets/hollowengine/ui/styles/widgets.hss")).readText())
        HollowUiSurface(stylesheet = styles).use { surface ->
            surface.setContent {
                Column(modifier = Modifier.size(158.px, 50.px)) {
                    UiDropdown("source", "prefab/Orbit/Dolly/Twilight Camera (664a9aac/color)", false, {}, emptyList(),
                        tags = listOf("texture-source"))
                }
            }
            val frame = surface.frame(158f, 50f, -1f, -1f, 0L)
            val arrow = frame.layout[frame.nodes.single { "dropdown-button-arrow" in it.tags }].rect
            val label = UiCommandRenderer().collect(frame.root, frame.layout).filterIsInstance<DrawTextCommand>().single()
            assertTrue(arrow.x + arrow.width <= 158f && arrow.width > 0f)
            assertTrue(label.rect.width > 0f && label.rect.x + label.rect.width < arrow.x)
            assertEquals(UiTextOverflow.DOTS, label.overflow)
            assertTrue(UiTextOverflowResolver.ellipsizeLine(label, label.layout.lines.single()).text.endsWith("..."))
        }
    }

    @Test
    fun `fitting hidden text does not create a clip barrier`() {
        assertFalse(requiresTextClip(UiTextOverflow.HIDDEN, 80f, 20f, 100f, 30f, 0f, 0f))
    }

    @Test
    fun `overflowing or scrolled text keeps its clip`() {
        assertTrue(requiresTextClip(UiTextOverflow.HIDDEN, 120f, 20f, 100f, 30f, 0f, 0f))
        assertTrue(requiresTextClip(UiTextOverflow.HIDDEN, 80f, 40f, 100f, 30f, 0f, 0f))
        assertTrue(requiresTextClip(UiTextOverflow.HIDDEN, 80f, 20f, 100f, 30f, 1f, 0f))
    }

    @Test
    fun `show overflow never clips`() {
        assertFalse(requiresTextClip(UiTextOverflow.SHOW, 120f, 40f, 100f, 30f, 1f, 1f))
    }

    @Test
    fun `overflow on a Text container reaches its span and produces dots`() {
        val span = SpanNode("a_very_long_asset_name.json")
        val text = BoxNode(
            measurePolicy = UiMeasurePolicies.InlineFlow,
            modifiers = listOf(
                Modifier.size(40.px, 12.px).fontFamily(TestFontFamily).fontSize(10f)
                    .textWrap(false).textOverflow(UiTextOverflow.DOTS),
            ),
        ).also { node ->
            node.children += span
            span.layoutState.attachTo(node)
        }
        val root = BoxNode(measurePolicy = UiMeasurePolicies.Column).also { node ->
            node.children += text
            text.layoutState.attachTo(node)
        }
        UiModifierResolver().resolve(root, animate = false)
        val layout = UiLayoutPipeline().compute(root, 100f, 100f, UiScrollState())
        val command = UiCommandRenderer().collect(root, layout).filterIsInstance<DrawTextCommand>().single()

        assertEquals(UiTextOverflow.DOTS, command.overflow)
        assertEquals(40f, command.rect.width, 0.5f)
        val displayed = UiTextOverflowResolver.ellipsizeLine(command, command.layout.lines.single())
        assertTrue(displayed.text.endsWith("..."), "overflow result was '${displayed.text}'")
    }

    @Test
    fun `shortened text keeps the spaces between its words`() {
        val span = SpanNode("one two three four five six")
        val text = BoxNode(
            measurePolicy = UiMeasurePolicies.InlineFlow,
            modifiers = listOf(
                Modifier.size(70.px, 12.px).fontFamily(TestFontFamily).fontSize(10f)
                    .textWrap(false).textOverflow(UiTextOverflow.DOTS),
            ),
        ).also { node ->
            node.children += span
            span.layoutState.attachTo(node)
        }
        val root = BoxNode(measurePolicy = UiMeasurePolicies.Column).also { node ->
            node.children += text
            text.layoutState.attachTo(node)
        }
        UiModifierResolver().resolve(root, animate = false)
        val layout = UiLayoutPipeline().compute(root, 100f, 100f, UiScrollState())
        val command = UiCommandRenderer().collect(root, layout).filterIsInstance<DrawTextCommand>().single()

        val displayed = UiTextOverflowResolver.ellipsizeLine(command, command.layout.lines.single())
        assertTrue(displayed.text.startsWith("one two"), "overflow result was '${displayed.text}'")
        val runs = displayed.fragments.filterIsInstance<UiTextRun>()
        assertTrue(runs.zipWithNext().all { (left, right) -> right.x > left.x + left.width - 0.01f })
        assertTrue(runs[1].x > runs[0].x + runs[0].width + 0.5f, "the words were drawn back to back")
    }
}
