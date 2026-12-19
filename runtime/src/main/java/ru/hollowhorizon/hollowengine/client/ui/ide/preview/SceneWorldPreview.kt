package ru.hollowhorizon.hollowengine.client.ui.ide.preview

import androidx.compose.runtime.*
import com.mojang.blaze3d.pipeline.TextureTarget
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3f
import org.lwjgl.opengl.GL33
import ru.hollowhorizon.hollowengine.client.camera.CameraPose
import ru.hollowhorizon.hollowengine.client.ui.widgets.SceneViewportFieldOfView
import ru.hollowhorizon.hollowengine.client.ui.widgets.SceneViewportState
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldSpace
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f

/** Convert the local orbit camera to Minecraft's world-space pitch, yaw and roll. */
internal fun SceneWorldSpace.cameraPose(view: Matrix4f): CameraPose {
    val q = Quaternionf(rotation.x, rotation.y, rotation.z, rotation.w)
    val eye = q.transform(view.originAffine(Vector3f()))
    val orientation = q.mul(view.getNormalizedRotation(Quaternionf()).conjugate())
    val angles = orientation.getEulerAnglesYXZ(Vector3f())
    val degrees = 180f / Math.PI.toFloat()
    return CameraPose(
        Vec3f((position.x + eye.x).toFloat(), (position.y + eye.y).toFloat(), (position.z + eye.z).toFloat()),
        Vec3f(-angles.x * degrees, 180f - angles.y * degrees, angles.z * degrees),
        SceneViewportFieldOfView,
    )
}

/** Both attachments use the same local view and projection as the terrain pass. Render thread only. */
internal class SceneWorldPreview(viewport: SceneViewportState, origin: () -> SceneWorldSpace) {
    var localView = Matrix4f()
        private set
    val view = WorldPreviewView {
        localView = viewport.viewMatrix()
        WorldCameraPreviewFrame(origin().cameraPose(localView))
    }

    fun copyTo(destination: TextureTarget): Matrix4f? {
        val image = WorldCameraPreviewRenderer.image(view) ?: return null
        val source = image.target
        val previous = GL33.glGetInteger(GL33.GL_READ_FRAMEBUFFER_BINDING)
        try {
            GL33.glBindFramebuffer(GL33.GL_READ_FRAMEBUFFER, source.frameBufferId)
            GL33.glBlitFramebuffer(0, 0, source.width, source.height, 0, 0, destination.width, destination.height,
                GL33.GL_COLOR_BUFFER_BIT or GL33.GL_DEPTH_BUFFER_BIT, GL33.GL_NEAREST)
        } finally {
            GL33.glBindFramebuffer(GL33.GL_READ_FRAMEBUFFER, previous)
        }
        return Matrix4f(image.projection)
    }
}

@Composable
internal fun rememberSceneWorldPreview(viewport: SceneViewportState, space: SceneWorldSpace): SceneWorldPreview {
    val latest = rememberUpdatedState(space)
    val preview = remember(viewport) { SceneWorldPreview(viewport) { latest.value } }
    DisposableEffect(preview) {
        WorldCameraPreviewRenderer.add(preview.view)
        onDispose { WorldCameraPreviewRenderer.remove(preview.view) }
    }
    return preview
}
