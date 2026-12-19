package ru.hollowhorizon.hollowengine.client.ui.scene

import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.client.shadergraph.WorldPostInputs
import ru.hollowhorizon.hollowengine.client.ui.HollowUiFrame
import ru.hollowhorizon.hollowengine.client.ui.style.*

/** Request player buffers before the first HUD frame that samples them, including animated materials. */
fun HollowUiFrame.requestPlayerInputs() {
    for (node in layout.nodes.keys) {
        val style = node.resolvedSnapshot
        val paint = style.background as? UiPaint.Shader
        if (paint == null && style.filter.effects.isEmpty() && style.backdropFilter.effects.isEmpty()) continue
        if (!node.hasVisibleOpacity()) continue
        paint?.material?.requestInputs()
        for (effect in style.filter.effects) effect.requestInputs()
        for (effect in style.backdropFilter.effects) effect.requestInputs()
    }
}

private fun UiFilterEffect.requestInputs() {
    val path = graphPath
    if (path.isBlank()) return
    ShaderMaterials.code(path)?.let { WorldPostInputs.request(it.inputs) }
}
