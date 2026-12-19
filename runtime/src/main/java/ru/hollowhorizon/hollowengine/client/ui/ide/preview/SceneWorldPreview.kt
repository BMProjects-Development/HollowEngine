package ru.hollowhorizon.hollowengine.client.ui.ide.preview

import androidx.compose.runtime.*
import com.mojang.blaze3d.pipeline.TextureTarget
import org.joml.Intersectionf
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3f
import org.lwjgl.opengl.GL33
import ru.hollowhorizon.hollowengine.client.camera.CameraPose
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.widgets.OrbitPointer
import ru.hollowhorizon.hollowengine.client.ui.widgets.SceneViewportFieldOfView
import ru.hollowhorizon.hollowengine.client.ui.widgets.SceneViewportState
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldSpace
import ru.hollowhorizon.hollowengine.common.scene.calculateBounds
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f

/** Measure depth on the staged actor under the pointer, falling back to the orbit plane in empty space. */
internal fun SceneViewportState.worldPointer(rect: UiRect, x: Float, y: Float, root: SceneObject?): OrbitPointer {
    val basis = cameraBasis()
    val scale = unitsPerPixel(rect.height)
    val offset = Vector3f(basis.right).mul((x - rect.x - rect.width / 2f) * scale)
        .fma((rect.y + rect.height / 2f - y) * scale, basis.up)
    val eye = basis.eye
    val direction = Vector3f(basis.forward).add(offset)
    var nearest: Float? = null
    if (root != null && !root.isRemoved) for (actor in root.physicalChildren) {
        val box = actor.calculateBounds() ?: continue
        val min = box.min
        val max = box.max
        if (!Intersectionf.testRayAab(eye.x, eye.y, eye.z, direction.x, direction.y, direction.z,
                min.x, min.y, min.z, max.x, max.y, max.z)) continue
        val center = box.center
        val depth = Vector3f(center.x, center.y, center.z).sub(eye).dot(basis.forward)
        if (depth > 0f && (nearest == null || depth < nearest)) nearest = depth
    }
    return OrbitPointer(offset, nearest)
}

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
