package ru.hollowhorizon.hollowengine.client.ui.scene

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.client.textures.SceneTextures
import ru.hollowhorizon.hollowengine.client.ui.HollowUiFrame
import ru.hollowhorizon.hollowengine.client.ui.UiNode
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.SceneCameraImages
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.layout.intersect
import ru.hollowhorizon.hollowengine.client.ui.layout.shownRect
import ru.hollowhorizon.hollowengine.client.ui.style.opacity
import ru.hollowhorizon.hollowengine.common.scene.SceneCamera
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.spatialScope
import ru.hollowhorizon.hollowengine.common.textures.TextureContext
import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.common.ui.scene.SurfaceResolution
import kotlin.math.roundToInt

internal fun UiNode.hasVisibleOpacity(): Boolean {
    var current: UiNode? = this
    while (current != null) {
        if (current.resolvedSnapshot.opacity <= 0f) return false
        current = current.layoutState.parentNode
    }
    return true
}

internal sealed interface CameraConsumer {
    data object Image : CameraConsumer
    data object Auxiliary : CameraConsumer
    class Material(val path: String) : CameraConsumer
}

/** Measurements are taken from the frame being drawn, after layout and clipping. */
internal abstract class SizedImageRequest(
    private val nodeId: String, private val contentId: String,
) : () -> ResourceLocation? {
    data class Output(val bounds: UiRect, val visible: Boolean) {
        /** Fit the full UI into the physical target independently of the editor's visible window. */
        fun pixelSize(viewport: UiRect, width: Int, height: Int): SurfaceResolution? {
            if (width <= 0 || height <= 0 || viewport.width <= 0f || viewport.height <= 0f) return null
            if (bounds.width <= 0f || bounds.height <= 0f) return null
            val scale = minOf(width / maxOf(viewport.width, bounds.width), height / maxOf(viewport.height, bounds.height))
            return SurfaceResolution((bounds.width * scale).roundToInt().coerceIn(1, width),
                (bounds.height * scale).roundToInt().coerceIn(1, height))
        }
    }

    internal fun output(frame: HollowUiFrame): Output? {
        val widget = frame.nodeByIdentifier(nodeId) ?: return null
        val layout = frame.layout.nodes[widget] ?: return null
        val bounds = layout.shownRect()
        val clipped = layout.clip.intersect(bounds)
        if (clipped.width <= 0f || clipped.height <= 0f) return null
        val content = frame.nodeByIdentifier(contentId)?.let { frame.layout.nodes[it] } ?: return null
        if (content.rect.width <= 0f || content.rect.height <= 0f) return null
        val fitted = content.shownRect()
        val size = UiRect(0f, 0f, layout.rect.width * (fitted.width / content.rect.width),
            layout.rect.height * (fitted.height / content.rect.height))
        return Output(size, widget.hasVisibleOpacity())
    }

    abstract fun prepare(frame: HollowUiFrame, width: Int, height: Int, beforeWorld: Boolean)
}

internal class MaterialImageRequest(
    private val node: SceneObject, private val source: TextureSource.Output, nodeId: String, contentId: String,
) : SizedImageRequest(nodeId, contentId) {
    private var size: SurfaceResolution? = null

    override fun prepare(frame: HollowUiFrame, width: Int, height: Int, beforeWorld: Boolean) {
        size = output(frame)?.takeIf { it.visible }?.pixelSize(frame.layout[frame.root].rect, width, height)
    }

    override fun invoke() = size?.let { SceneTextures.resolve(node, source, it.width, it.height) }
}

internal class CameraImageRequest(
    private val camera: SceneCamera?, nodeId: String, contentId: String,
    private val editor: Boolean, private val context: TextureContext,
    private val consumer: CameraConsumer,
) : SizedImageRequest(nodeId, contentId) {
    private var prepared = false
    private var visible = false

    override fun prepare(frame: HollowUiFrame, width: Int, height: Int, beforeWorld: Boolean) {
        if (prepared && !beforeWorld) return
        prepared = beforeWorld
        val output = output(frame)
        visible = output?.visible == true
        if (output == null || camera == null) return
        val size = output.pixelSize(frame.layout[frame.root].rect, width, height) ?: return
        SceneCameraImages.request(camera, size.width, size.height, editor, visible)
    }

    fun presentation(): CameraPresentation {
        if (!prepared || consumer == CameraConsumer.Auxiliary || !visible || editor || camera?.sceneObject?.spatialScope != null)
            return CameraPresentation.NONE
        if (camera == null || !SceneCameraImages.worldReady(camera)) return CameraPresentation.UNAVAILABLE
        if (consumer is CameraConsumer.Material && ShaderMaterials.postProgram(consumer.path) == null)
            return CameraPresentation.UNAVAILABLE
        return CameraPresentation.READY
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

/** Images and material inputs can present a shot. Masks, local previews and hidden warmups cannot. */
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
fun HollowUiFrame.prepareCameraImages(width: Int, height: Int, beforeWorld: Boolean = true) {
    for (request in textureRequests.values) if (request is SizedImageRequest) request.prepare(this, width, height, beforeWorld)
}
