package ru.hollowhorizon.hollowengine.client.ui.layout

import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollHandle
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollState
import ru.hollowhorizon.hollowengine.client.ui.style.UiModifierResolver
import ru.hollowhorizon.hollowengine.common.ui.scene.AnchorPoint
import ru.hollowhorizon.hollowengine.common.utils.Color
import kotlin.test.*

class UiAnchorLayoutTest {
    private val pipeline = UiLayoutPipeline()
    private val resolver = UiModifierResolver()
    private val scroll = UiScrollState()
    private val root = BoxNode("root", modifiers = listOf(Modifier.size(400.px, 240.px)))
    private val start = AnchorPoint(0f, 0f)

    private fun UiNode.box(id: String, modifier: Modifier): BoxNode =
        BoxNode(id, modifiers = listOf(modifier)).also {
            children.add(it)
            it.layoutState.attachTo(this)
        }

    private fun layout(previous: UiLayoutResult? = null): UiLayoutResult {
        resolver.resolve(root, animate = false)
        return pipeline.compute(root, 400f, 240f, scroll, previous = previous)
    }

    private fun UiLayoutNode.checkPoint(x: Float, y: Float, u: Float = 0f, v: Float = 0f) {
        val point = worldTransform.transform(u, v)
        assertEquals(x, point.x, 0.001f, "x of ${node.id}")
        assertEquals(y, point.y, 0.001f, "y of ${node.id}")
        val local = assertNotNull(inputTransform.inverse()).transform(x, y)
        assertEquals(u, local.x, 0.001f)
        assertEquals(v, local.y, 0.001f)
    }

    @Test
    fun `a later target changes an entire chain inside a retained sibling on the same frame`() {
        val group = root.box("group", Modifier.size(300.px, 160.px))
        fun link(target: String) = Modifier.size(20.px, 20.px)
            .anchor(UiLayoutAnchor(target, AnchorPoint(1f, 0.5f), AnchorPoint(0f, 0.5f)))
            .scenePose(UiTransform(translate = UiVec3(8f, 0f)))
        val third = group.box("third", link("second"))
        val second = group.box("second", link("first"))
        val first = group.box("first", link("title"))
        val title = root.box("title", Modifier.position(40.px, 40.px).size(100.px, 20.px))
        val before = layout()
        before[first].checkPoint(148f, 40f)
        before[third].checkPoint(204f, 40f)
        val plan = assertNotNull(root.layoutState.anchorPlan)
        title.add(Modifier.size(130.px, 20.px))
        val next = layout(before)
        assertSame(plan, root.layoutState.anchorPlan)
        assertSame(before[group], next[group])
        next[first].checkPoint(178f, 40f)
        next[second].checkPoint(206f, 40f)
        next[third].checkPoint(234f, 40f)
        before[first].checkPoint(148f, 40f)
        val full = layout()
        assertTrue(full[third].worldTransform.sameAs(next[third].worldTransform))
        first.add(link("root"))
        layout(next)[first].checkPoint(408f, 110f)
        assertNotSame(plan, root.layoutState.anchorPlan)
    }

    @Test
    fun `all inheritance combinations respect the common ancestor reflection and local offset`() {
        val parent = root.box("shared", Modifier.size(200.px, 160.px).pivot(0.px, 0.px).scale(2f))
        val links = (0..7).map { flags ->
            parent.box("item$flags", Modifier.position(7.px, 9.px).size(10.px, 10.px)
                .anchor(UiLayoutAnchor("target", start, start, flags and 1 != 0, flags and 2 != 0, flags and 4 != 0))
                .scenePose(UiTransform(translate = UiVec3(1f, 2f))))
        }
        parent.box("target", Modifier.position(40.px, 30.px).size(10.px, 10.px)
            .pivot(0.px, 0.px).rotate(z = 90f).scale(3f, -2f))
        val result = layout()
        for ((flags, link) in links.withIndex()) {
            val x = if (flags and 1 != 0) 40f else 7f
            val y = if (flags and 1 != 0) 30f else 9f
            val dx = if (flags and 4 != 0) 3f else 1f
            val dy = if (flags and 4 != 0) -4f else 2f
            val rotate = flags and 2 != 0
            result[link].checkPoint(2f * (x + if (rotate) -dy else dx), 2f * (y + if (rotate) dx else dy))
        }
    }

    @Test
    fun `a cycle through a parent falls back without disabling an outside consumer`() {
        fun linked(id: String) = Modifier.size(40.px, 40.px).anchor(UiLayoutAnchor(id, start, start))
        val parent = root.box("parent", linked("child").position(30.px, 20.px))
        val child = parent.box("child", Modifier.size(10.px, 10.px).position(3.px, 8.px))
        val follow = root.box("follow", linked("child"))
        val result = layout()
        assertEquals(UiAnchorIssue.CYCLE, result[parent].anchor?.issue)
        result[parent].checkPoint(30f, 20f)
        result[child].checkPoint(33f, 28f)
        result[follow].checkPoint(33f, 28f)
        assertNull(result[follow].anchor?.issue)
        parent.add(linked("missing"))
        val next = layout(result)
        assertEquals(UiAnchorIssue.MISSING_TARGET, next[parent].anchor?.issue)
        next[follow].checkPoint(33f, 28f)
    }

    @Test
    fun `rescroll updates a clipped anchored subtree outside the scroll container`() {
        val handle = UiScrollHandle()
        val group = root.box("group", Modifier.size(20.px, 20.px).clip()
            .anchor(UiLayoutAnchor("target", start, start)))
        val button = group.box("child", Modifier.size(40.px, 20.px).input(clickable = true))
        val container = root.box("scroll", Modifier.position(50.px, 0.px).size(150.px, 80.px)
            .then(ScrollModifier(UiScrollSpec(horizontal = false, state = handle))))
        container.box("target", Modifier.position(0.px, 120.px).size(100.px, 90.px))
        val initial = layout()
        initial[group].checkPoint(50f, 120f)
        handle.offsetY = 50f
        val next = assertNotNull(pipeline.rescroll(root, initial, scroll))
        next[button].checkPoint(50f, 70f)
        assertEquals(UiRect(50f, 70f, 20f, 20f), next[button].clip)
        val full = layout()
        assertEquals(full[button].clip, next[button].clip)
        assertTrue(full[button].inputTransform.sameAs(next[button].inputTransform))
        assertEquals(initial[container].scrollRange, next[container].scrollRange)
    }

    @Test
    fun `a row keeps its slot and a moved element draws and accepts input inside its own clip`() {
        val row = root.box("row", Modifier.size(240.px, 50.px).clip())
        row.measurePolicy = UiMeasurePolicies.Row
        val linked = row.box("linked", Modifier.size(30.px, 20.px)
            .anchor(UiLayoutAnchor("target", start, start))
            .background(Color(1f, 0f, 0f)).input(clickable = true))
        val sibling = row.box("sibling", Modifier.size(30.px, 20.px))
        root.box("target", Modifier.position(220.px, 10.px).size(5.px, 5.px))
        val result = layout()
        assertEquals(0f, result[linked].rect.x)
        assertEquals(30f, result[sibling].rect.x)
        result[linked].checkPoint(220f, 10f)
        val command = UiCommandRenderer().collect(root, result).filterIsInstance<DrawBoxCommand>()
            .single { it.node === linked }
        assertTrue(command.transform.sameAs(result[linked].worldTransform))
        val frame = HollowUiFrame(root, result.traversalOrder, result)
        assertSame(linked, frame.hitTest(235f, 16f)?.node)
        assertNull(frame.hitTest(245f, 16f))
        assertNull(frame.hitTest(12f, 16f))
    }

    @Test
    fun `an unclipped offscreen ancestor does not cull an anchored control in the viewport`() {
        root.add(Modifier.clip())
        val group = root.box("outside", Modifier.size(30.px, 20.px).position(500.px, 0.px))
        val child = group.box("child", Modifier.size(10.px, 10.px).background(Color(1f, 0f, 0f))
            .anchor(UiLayoutAnchor("root", AnchorPoint(), start)))
        val result = layout()
        result[child].checkPoint(200f, 120f)
        assertTrue(UiCommandRenderer().collect(root, result).any { it is DrawBoxCommand && it.node === child })
    }

    @Test
    fun `an offset in a new rotated basis preserves the selected point with a separate pivot`() {
        val parent = root.box("parent", Modifier.size(300.px, 150.px).scale(1.25f))
        val item = parent.box("item", Modifier.size(40.px, 20.px).position(20.px, 30.px)
            .pivot(0.px, 0.px).rotate(z = 15f))
        parent.box("target", Modifier.size(50.px, 20.px).position(100.px, 50.px).rotate(z = 60f).scale(2f))
        val first = layout()
        val before = first[item].worldTransform.transform(40f, 10f)
        item.add(Modifier.anchor(UiLayoutAnchor("target", start, AnchorPoint(1f, 0.5f), true, true, true)))
        val second = layout(first)
        val after = second[item].worldTransform.transform(40f, 10f)
        val placement = assertNotNull(second[item].anchor)
        val delta = assertNotNull(placement.offsetDelta(second[parent].worldTransform, before, after))
        item.add(Modifier.scenePose(UiTransform(translate = delta)))
        layout(second)[item].checkPoint(before.x, before.y, 40f, 10f)
        assertNull(placement.offsetDelta(UiMatrix4.scale(0f, 1f, 1f), before, after))
    }

    @Test
    fun `a perspective target projects its point and a collapsed target recovers after scaling`() {
        val item = root.box("item", Modifier.size(12.px, 12.px).position(9.px, 6.px)
            .anchor(UiLayoutAnchor("target", AnchorPoint(1f, 0f), start, true, true, true)))
        val target = root.box("target", Modifier.size(60.px, 20.px).pivot(0.px, 0.px)
            .rotate(y = 30f).perspective(200f))
        val result = layout()
        val projected = result[target].worldTransform.transform(60f, 0f)
        result[item].checkPoint(projected.x, projected.y)
        assertEquals(UiAnchorIssue.PERSPECTIVE, result[item].anchor?.issue)
        target.modifiers[0] = Modifier.size(60.px, 20.px).scale(0f)
        val collapsed = layout(result)
        assertEquals(UiAnchorIssue.SINGULAR, collapsed[item].anchor?.issue)
        collapsed[item].checkPoint(9f, 6f)
        target.modifiers[0] = Modifier.size(60.px, 20.px)
        val restored = layout(collapsed)
        restored[item].checkPoint(60f, 0f)
        assertNull(restored[item].anchor?.issue)
    }
}
