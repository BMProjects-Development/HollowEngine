package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraphPreview
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.panels.UiPanelTexture
import ru.hollowhorizon.hollowengine.client.ui.style.UiGradientStop
import ru.hollowhorizon.hollowengine.common.ui.scene.SurfaceResolution
import ru.hollowhorizon.hollowengine.common.utils.Color

internal val previewStops = listOf(
    UiGradientStop(0f, Color(0.13f, 0.62f, 1f)), UiGradientStop(0.48f, Color(0.21f, 0.26f, 0.65f)),
    UiGradientStop(1f, Color(1f, 0.43f, 0.16f)),
)

/** Premultiplied input with soft edges, translucent overlap and native UI glyphs. */
internal class ShaderPreviewSample {
    private val plate = UiPanelTexture(publish = false)

    fun texture(): Int {
        if (plate.textureId != 0) return plate.textureId
        val width = 160
        val height = (width * ShaderGraphPreview.SCREEN_ASPECT).toInt()
        val root = BoxNode(modifiers = listOf(Modifier.size(width.px, height.px)))
        fun swatch(x: Int, y: Int, size: Int, color: Color) {
            root.children.add(BoxNode(modifiers = listOf(Modifier.position(x.px, y.px)
                .size(size.px, size.px).background(color).borderRadius(size / 2f))))
        }
        swatch(9, 8, 74, Color(0.13f, 0.87f, 0.84f, 0.68f))
        swatch(85, 55, 66, Color(1f, 0.28f, 0.44f, 0.75f))
        root.children.add(BoxNode(modifiers = listOf(Modifier.position(16.px, 26.px)
            .size(128.px, 76.px).background(90f, previewStops).borderRadius(14f).clip())))
        val label = BoxNode(measurePolicy = UiMeasurePolicies.InlineFlow, modifiers = listOf(
            Modifier.position(47.px, 43.px).size(100.px, 66.px).fontSize(48f).foreground(Color.WHITE),
        ))
        label.children.add(SpanNode("Aa", null, emptyList(), emptyList()))
        root.children.add(label)
        val frame = HollowUiRuntime().frame(root, width.toFloat(), height.toFloat(), -1f, -1f)
        plate.draw(frame, SurfaceResolution(width, height), 2, null)
        return plate.textureId
    }

    fun release() = plate.close()
}
