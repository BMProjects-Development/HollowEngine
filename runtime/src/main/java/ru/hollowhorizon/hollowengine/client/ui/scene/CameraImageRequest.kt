package ru.hollowhorizon.hollowengine.client.ui.scene

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.ui.HollowUiFrame
import ru.hollowhorizon.hollowengine.client.ui.UiNode
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.SceneCameraImages
import ru.hollowhorizon.hollowengine.client.ui.layout.intersect
import ru.hollowhorizon.hollowengine.client.ui.layout.shownRect
import ru.hollowhorizon.hollowengine.client.ui.style.opacity
import ru.hollowhorizon.hollowengine.common.scene.SceneCamera
import ru.hollowhorizon.hollowengine.common.ui.scene.TextureContext
import kotlin.math.ceil

/** Only render-thread consumers measure camera outputs or resolve their GL textures. */
internal class CameraImageRequest(
    private val camera: SceneCamera, private val nodeId: String,
    private val editor: Boolean, private val context: TextureContext,
) : () -> ResourceLocation? {
    private var prepared = false

    data class Output(val bounds: UiRect, val visible: Boolean)

    internal fun output(frame: HollowUiFrame): Output? {
        val widget = frame.nodeByIdentifier(nodeId) ?: return null
        val layout = frame.layout.nodes[widget] ?: return null
        val bounds = layout.shownRect()
        val clipped = layout.clip.intersect(bounds)
        if (clipped.width <= 0f || clipped.height <= 0f) return null
        var current: UiNode? = widget
        while (current != null) {
            if (current.resolvedSnapshot.opacity <= 0f) return Output(bounds, visible = false)
            current = current.layoutState.parentNode
        }
        return Output(bounds, visible = true)
    }

    fun prepare(frame: HollowUiFrame, scale: Float, beforeWorld: Boolean) {
        if (prepared && !beforeWorld) return
        val (bounds, visible) = output(frame) ?: return
        SceneCameraImages.request(camera, ceil(bounds.width * scale).toInt(), ceil(bounds.height * scale).toInt(), editor, visible)
        prepared = beforeWorld
    }

    override fun invoke() = camera.texture("color", context)
}

/** A playback host can request the current frame before the world's camera passes start. */
fun HollowUiFrame.prepareCameraImages(scale: Float, beforeWorld: Boolean = true) {
    for (request in textureRequests.values) if (request is CameraImageRequest) request.prepare(this, scale, beforeWorld)
}
