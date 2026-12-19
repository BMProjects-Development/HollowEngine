package ru.hollowhorizon.hollowengine.client.ui.scene

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.ui.HollowUiFrame
import ru.hollowhorizon.hollowengine.client.ui.UiNode
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.SceneCameraImages
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.layout.intersect
import ru.hollowhorizon.hollowengine.client.ui.layout.shownRect
import ru.hollowhorizon.hollowengine.client.ui.style.opacity
import ru.hollowhorizon.hollowengine.common.scene.SceneCamera
import ru.hollowhorizon.hollowengine.common.scene.spatialScope
import ru.hollowhorizon.hollowengine.common.ui.scene.TextureContext
import kotlin.math.ceil

internal fun UiNode.hasVisibleOpacity(): Boolean {
    var current: UiNode? = this
    while (current != null) {
        if (current.resolvedSnapshot.opacity <= 0f) return false
        current = current.layoutState.parentNode
    }
    return true
}

/** Only render-thread consumers measure camera outputs or resolve their GL textures. */
internal class CameraImageRequest(
    private val camera: SceneCamera?, private val nodeId: String,
    private val editor: Boolean, private val context: TextureContext,
    private val displayed: Boolean,
) : () -> ResourceLocation? {
    private var prepared = false
    private var visible = false

    data class Output(val bounds: UiRect, val visible: Boolean)

    internal fun output(frame: HollowUiFrame): Output? {
        val widget = frame.nodeByIdentifier(nodeId) ?: return null
        val layout = frame.layout.nodes[widget] ?: return null
        val bounds = layout.shownRect()
        val clipped = layout.clip.intersect(bounds)
        if (clipped.width <= 0f || clipped.height <= 0f) return null
        return Output(bounds, widget.hasVisibleOpacity())
    }

    fun prepare(frame: HollowUiFrame, scale: Float, beforeWorld: Boolean) {
        if (prepared && !beforeWorld) return
        prepared = beforeWorld
        val output = output(frame)
        visible = output?.visible == true
        if (output == null || camera == null) return
        val bounds = output.bounds
        SceneCameraImages.request(camera, ceil(bounds.width * scale).toInt(), ceil(bounds.height * scale).toInt(), editor, visible)
    }

    fun presentation(): CameraPresentation {
        if (!prepared || !displayed || !visible || editor || camera?.sceneObject?.spatialScope != null)
            return CameraPresentation.NONE
        return if (camera != null && SceneCameraImages.worldReady(camera)) CameraPresentation.READY
        else CameraPresentation.UNAVAILABLE
    }

    fun visibleWorldCamera(frame: HollowUiFrame): SceneCamera? {
        val eye = camera?.sceneObject ?: return null
        return camera.takeIf { it.validClipRange && eye.spatialScope == null && output(frame)?.visible == true }
    }

    override fun invoke() = camera?.texture("color", context)
}

enum class CameraPresentation { NONE, UNAVAILABLE, READY }

/** Includes visible sampler inputs, but excludes local scene views and Iris warmups. */
fun HollowUiFrame.forEachVisibleWorldCamera(visit: (SceneCamera) -> Unit) {
    for (request in textureRequests.values) {
        if (request is CameraImageRequest) request.visibleWorldCamera(this)?.let(visit)
    }
}

/** A crossfade can still display one available shot. Samplers and hidden warmups never replace the player. */
fun HollowUiFrame.cameraPresentation(): CameraPresentation {
    var result = CameraPresentation.NONE
    for (request in textureRequests.values) {
        if (request !is CameraImageRequest) continue
        when (request.presentation()) {
            CameraPresentation.READY -> return CameraPresentation.READY
            CameraPresentation.UNAVAILABLE -> result = CameraPresentation.UNAVAILABLE
            CameraPresentation.NONE -> Unit
        }
    }
    return result
}

/** A playback host can request the current frame before the world's camera passes start. */
fun HollowUiFrame.prepareCameraImages(scale: Float, beforeWorld: Boolean = true) {
    for (request in textureRequests.values) if (request is CameraImageRequest) request.prepare(this, scale, beforeWorld)
}
