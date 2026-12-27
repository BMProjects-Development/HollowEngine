package ru.hollowhorizon.hollowengine.client.ui.ide.preview

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.render.WorldSceneBinding
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.panels.UiPanelTexture
import ru.hollowhorizon.hollowengine.client.ui.scene.ClientUiSceneView
import ru.hollowhorizon.hollowengine.client.ui.widgets.SceneViewportRenderer
import ru.hollowhorizon.hollowengine.client.ui.widgets.SceneViewportState
import ru.hollowhorizon.hollowengine.common.scene.SceneCamera
import ru.hollowhorizon.hollowengine.common.scene.spatialScope
import ru.hollowhorizon.hollowengine.common.scene.needsWorldChunks
import ru.hollowhorizon.hollowengine.common.ui.scene.SurfaceResolution
import ru.hollowhorizon.hollowengine.fabric.internal.rendering.IrisPreviewPipeline
import java.util.IdentityHashMap

/** Render-thread requests. All consumers of a camera share its largest requested image. */
internal object SceneCameraImages {
    private val outputs = IdentityHashMap<SceneCamera, Output>()
    private var level: ClientLevel? = null
    private var transparent: UiPanelTexture? = null

    /** First requests from a late UI pass wait for the next world render. */
    private fun emptyImage(): ResourceLocation {
        val image = transparent ?: UiPanelTexture().also {
            it.clear()
            transparent = it
        }
        return image.location
    }
    val pending get() = outputs.isNotEmpty()
    val pendingEditorView get() = outputs.values.any { it.editor }

    fun beginFrame(current: ClientLevel?) {
        if (current !== level) {
            close()
            level = current
        }
        outputs.entries.removeIf { (camera, output) ->
            if (!camera.isActive || !output.used) {
                output.close()
                true
            } else {
                output.reset()
                false
            }
        }
    }

    fun request(camera: SceneCamera, width: Int, height: Int, editor: Boolean, visible: Boolean) {
        if (!camera.isActive) return
        if (!visible && (camera.sceneObject?.spatialScope != null || !IrisPreviewPipeline.active)) return
        val size = camera.frameSize(width, height, RenderSystem.maxSupportedTextureSize()) ?: return
        val output = outputs.getOrPut(camera) { Output() }
        output.used = true
        if (editor) output.editor = true
        if (visible) output.visible = true
        if ((output.requested?.width ?: 0) < size.width) output.requested = size
    }

    fun prepareWorld(current: ClientLevel?) {
        if (current == null || current !== level) return
        for ((camera, output) in outputs) {
            val size = output.requested
            val node = camera.sceneObject
            if (size == null || !camera.isActive || node == null || node.spatialScope != null) {
                output.detachWorld()
                continue
            }
            output.requested = null
            val frame = camera.capture(size) ?: continue
            output.prepare(frame)
        }
    }

    fun worldReady(camera: SceneCamera): Boolean {
        val view = outputs[camera]?.world ?: return false
        return !view.prepareOnly && view.texture != 0 && camera.isActive && camera.sceneObject?.isVisible == true
    }

    fun image(camera: SceneCamera): ResourceLocation? {
        val output = outputs[camera] ?: return null
        if (!camera.isActive || output.drawing || camera.sceneObject?.isVisible != true) return emptyImage()
        if (output.ready) return output.texture.location
        val local = camera.sceneObject?.spatialScope as? ClientUiSceneView
        output.drawing = true
        try {
            if (local != null) {
                val size = output.requested ?: return null
                output.renderLocal(camera, local, size)
            } else {
                val view = output.world ?: return emptyImage()
                if (view.texture == 0) return emptyImage()
                output.texture.publishColor(view.texture, output.worldSize, opaque = output.opaque)
                output.ready = true
            }
            return output.texture.location.takeIf { output.ready }
        } finally {
            output.drawing = false
        }
    }

    fun close() {
        outputs.values.forEach(Output::close)
        outputs.clear()
        transparent?.close()
        transparent = null
        level = null
    }

    private class Output : AutoCloseable {
        val texture = UiPanelTexture()
        var requested: SurfaceResolution? = null
        var used = false
        var editor = false
        var visible = false
        var drawing = false
        var ready = false
        var world: WorldPreviewView? = null
        val opaque get() = sampled.visibility.world
        lateinit var worldSize: SurfaceResolution
        private lateinit var sampled: WorldCameraPreviewFrame
        private var localRenderer: SceneViewportRenderer? = null
        private val viewport by lazy { SceneViewportState() }

        fun reset() {
            used = false
            ready = false
            if (localRenderer != null) requested = null
            world?.texture = 0
            world?.bounds = null
        }

        fun prepare(frame: SceneCameraFrame) {
            localRenderer?.close()
            localRenderer = null
            sampled = frame.worldFrame()
            val view = world ?: WorldPreviewView(output = true) { sampled }.also {
                WorldSceneBinding.of(frame.camera.scene).attach(it.context)
                WorldCameraPreviewRenderer.add(it)
                world = it
            }
            view.editorChunks = editor && frame.camera.needsWorldChunks
            view.prepareOnly = !visible
            visible = false
            editor = false
            worldSize = frame.size
            view.bounds = UiRect(0f, 0f, frame.size.width.toFloat(), frame.size.height.toFloat())
        }

        fun renderLocal(camera: SceneCamera, local: ClientUiSceneView, size: SurfaceResolution) {
            local.render {
                val eye = camera.sceneObject?.worldTransform?.getTranslation() ?: return@render
                val root = local.prepare(local, eye = eye) ?: return@render
                val frame = camera.capture(size) ?: return@render
                val renderer = localRenderer ?: SceneViewportRenderer().also { localRenderer = it }
                renderer.render(viewport, root, false, UiRect.Zero, PoseStack(), local, guides = false, camera = frame)
                texture.publishColor(renderer.texture, size, opaque = !local.transparent)
                ready = true
            }
        }

        fun detachWorld() {
            world?.let {
                WorldCameraPreviewRenderer.remove(it)
                it.context.close()
                world = null
            }
        }

        override fun close() {
            detachWorld()
            localRenderer?.close()
            texture.close()
        }
    }
}
