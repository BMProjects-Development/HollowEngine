package ru.hollowhorizon.hollowengine.client.ui.render

import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiLayoutPipeline
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollState
import ru.hollowhorizon.hollowengine.client.ui.style.UiModifierResolver
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterEffect
import ru.hollowhorizon.hollowengine.common.utils.Color
import kotlin.test.assertTrue
import kotlin.test.assertEquals

class UiLayerRenderPlanTest {
    @Test
    fun `a nested backdrop sees prior siblings before its own content and zero filters add no passes`() {
        val shader = material("test:panel.material")
        val chain = listOf<UiFilterEffect>(UiFilterEffect.Blur(2f), shader, UiFilterEffect.Blur(3f), shader)
        val before = BoxNode(id = "before", modifiers = listOf(Modifier.size(20.px, 20.px)
            .background(Color.WHITE).backdropFilter(UiFilterEffect.Blur(0f)).filter(UiFilterEffect.Grayscale(0f))))
        val child = BoxNode(id = "child", modifiers = listOf(Modifier.size(20.px, 20.px)
            .background(shader).backdropFilter(shader).filter(*chain.toTypedArray())))
        val root = BoxNode(id = "root", modifiers = listOf(Modifier.size(100.px, 100.px)
            .backdropFilter(shader).filter(shader))).also { it.children.addAll(listOf(before, child)) }
        UiModifierResolver().resolve(root)
        val layout = UiLayoutPipeline().compute(root, 200f, 200f, UiScrollState())
        val commands = UiCommandRenderer().collect(root, layout)
        val layer = UiLayerRenderPlan.create(commands).layers.single()
        assertTrue(commands[layer.startIndex - 1] is DrawBackdropFilterCommand)
        assertEquals(listOf("root", "child"), commands.filterIsInstance<DrawBackdropFilterCommand>().map { it.node.id })
        val nested = commands.indexOfFirst { it is DrawBackdropFilterCommand && it.node === child }
        val sibling = commands.indexOfFirst { it is DrawBoxCommand && it.node === before }
        assertTrue(sibling in (layer.startIndex + 1) until nested)
        assertEquals(chain, (commands[nested + 1] as BeginLayerCommand).filter.effects)
        assertEquals(listOf("root", "child"), commands.filterIsInstance<BeginLayerCommand>().map { it.node.id })
    }

    @Test
    fun `plan collects only top-level framebuffer ranges`() {
        val nested = BoxNode(
            id = "nested",
            modifiers = listOf(Modifier.size(20.px, 20.px).rotate(x = 12f).background(Color.WHITE)),
        )
        val first = BoxNode(
            id = "first",
            modifiers = listOf(Modifier.size(40.px, 40.px).rotate(y = 18f).background(Color.WHITE)),
        ).also { it.children += nested }
        val second = BoxNode(
            id = "second",
            modifiers = listOf(Modifier.size(40.px, 40.px).rotate(x = 8f).background(Color.WHITE)),
        )
        val root = BoxNode(measurePolicy = UiMeasurePolicies.Column).also {
            it.children += first
            it.children += second
        }
        UiModifierResolver().resolve(root)
        val layout = UiLayoutPipeline().compute(root, 200f, 200f, UiScrollState())
        val commands = UiCommandRenderer().collect(root, layout)

        val plan = UiLayerRenderPlan.create(commands)

        assertEquals(listOf("first", "second"), plan.layers.map { it.command.node.id })
        val firstRange = commands.subList(plan.layers.first().startIndex, plan.layers.first().endIndex + 1)
        assertEquals(2, firstRange.count { it is BeginLayerCommand })
    }
}
