package ru.hollowhorizon.hollowengine.client.ui.testing

import com.mojang.blaze3d.pipeline.TextureTarget
import net.minecraft.client.Minecraft
import ru.hollowhorizon.hollowengine.client.ui.HollowUiFrame
import ru.hollowhorizon.hollowengine.client.ui.render.MinecraftUiRenderer
import ru.hollowhorizon.hollowengine.client.ui.render.UiRenderTarget
import ru.hollowhorizon.hollowengine.client.ui.render.withOwnRenderTarget
import ru.hollowhorizon.hollowengine.client.ui.style.fontFamily
import ru.hollowhorizon.hollowengine.client.ui.text.UiTextRun
import ru.hollowhorizon.hollowengine.client.ui.text.UiTtfFont
import ru.hollowhorizon.hollowengine.client.ui.widgets.fontFamily

suspend fun prepareUiPreview(frame: HollowUiFrame) {
    val families = mutableMapOf<String, MutableSet<Int>>()
    fun collect(family: String?, text: String) {
        if (family == null || !UiTtfFont.isTtfFamily(family)) return
        val points = families.getOrPut(family) { mutableSetOf() }
        text.codePoints().forEach { points.add(it) }
    }
    for ((node, box) in frame.layout.nodes) {
        val layout = box.textLayout ?: continue
        val font = node.resolvedSnapshot.fontFamily
        for (line in layout.lines) {
            if (line.fragments.isEmpty()) collect(font, line.text)
            for (run in line.fragments) if (run is UiTextRun) collect(run.style.fontFamily ?: font, run.text)
        }
    }
    for ((family, points) in families) UiTtfFont.prepareGlyphs(family, points)
}

/** The framebuffer is valid only for the duration of [read]. */
fun renderUiPreview(frame: HollowUiFrame, width: Int, height: Int, read: (Int) -> Unit) {
    withOwnRenderTarget {
        val target = TextureTarget(width, height, true, Minecraft.ON_OSX)
        try {
            target.setClearColor(0.08f, 0.09f, 0.11f, 1f)
            target.clear(Minecraft.ON_OSX)
            val renderer = MinecraftUiRenderer()
            try {
                renderer.render(frame, UiRenderTarget(target.frameBufferId, 0, 0, width, height,
                    width.toFloat(), height.toFloat(), 1f))
                read(target.frameBufferId)
            } finally {
                renderer.close()
            }
        } finally {
            target.destroyBuffers()
        }
    }
}
