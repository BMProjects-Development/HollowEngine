package ru.hollowhorizon.hollowengine.client.ui.ide.preview

import androidx.compose.runtime.*
import com.mojang.blaze3d.pipeline.TextureTarget
import net.minecraft.client.Minecraft
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.CollisionContext
import org.joml.Intersectionf
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3d
import org.joml.Vector3f
import org.lwjgl.opengl.GL33
import ru.hollowhorizon.hollowengine.client.camera.CameraPose
import ru.hollowhorizon.hollowengine.client.render.WorldSceneBinding
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.widgets.OrbitPointer
import ru.hollowhorizon.hollowengine.client.ui.widgets.SceneViewportFieldOfView
import ru.hollowhorizon.hollowengine.client.ui.widgets.SceneViewportState
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldSpace
import ru.hollowhorizon.hollowengine.common.scene.calculateBounds
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f

internal fun SceneViewportState.pointerOffset(rect: UiRect, x: Float, y: Float): Vector3f {
    val basis = cameraBasis()
    val scale = unitsPerPixel(rect.height)
    return Vector3f(basis.right).mul((x - rect.x - rect.width / 2f) * scale)
        .fma((rect.y + rect.height / 2f - y) * scale, basis.up)
}

/** The ray parameter is forward depth, including at the edges of the viewport. */
internal fun SceneViewportState.worldPointer(
    rect: UiRect, x: Float, y: Float, root: SceneObject?, space: SceneWorldSpace? = null,
): OrbitPointer {
    val basis = cameraBasis()
    val offset = pointerOffset(rect, x, y)
    val eye = basis.eye
    val direction = Vector3f(basis.forward).add(offset)
    var nearest = space?.terrainDepth(eye, direction)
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

private fun SceneWorldSpace.terrainDepth(eye: Vector3f, direction: Vector3f): Float? {
    val minecraft = Minecraft.getInstance() ?: return null
    val level = minecraft.level ?: return null
    return rayDepth(eye, direction, minecraft.previewFarPlane.toDouble()) { from, to ->
        val hit = level.clip(ClipContext(from, to, ClipContext.Block.VISUAL, ClipContext.Fluid.ANY, CollisionContext.empty()))
        hit.location.takeIf { hit.type == HitResult.Type.BLOCK && !hit.isInside }
    }
}

internal inline fun SceneWorldSpace.rayDepth(
    eye: Vector3f, direction: Vector3f, farDepth: Double, trace: (Vec3, Vec3) -> Vec3?,
): Float? = traceRay(eye, direction, farDepth) { from, to ->
    val hit = trace(from, to) ?: return@traceRay null
    val ray = to.subtract(from)
    (hit.subtract(from).dot(ray) * farDepth / ray.lengthSqr()).toFloat().takeIf { it > 0f && it.isFinite() }
}

internal inline fun <T> SceneWorldSpace.traceRay(
    eye: Vector3f, direction: Vector3f, farDepth: Double, trace: (Vec3, Vec3) -> T?,
): T? {
    val origin = toWorld(Vec3f(eye.x, eye.y, eye.z))
    val ray = toWorld(Vec3f(direction.x, direction.y, direction.z)).sub(position)
    if (ray.lengthSquared() <= 0.0 || farDepth <= 0.0) return null
    val from = Vec3(origin.x, origin.y, origin.z)
    val step = Vec3(ray.x, ray.y, ray.z)
    return trace(from, from.add(step.scale(farDepth)))
}

/** Convert the local orbit camera to Minecraft's world-space pitch, yaw and roll. */
internal fun SceneWorldSpace.cameraPose(view: Matrix4f, absolute: Vector3d = Vector3d(), fov: Float = SceneViewportFieldOfView): CameraPose {
    val q = Quaternionf(rotation.x, rotation.y, rotation.z, rotation.w)
    val eye = view.originAffine(Vector3f())
    toWorld(Vec3f(eye.x, eye.y, eye.z), absolute)
    val orientation = q.mul(view.getNormalizedRotation(Quaternionf()).conjugate())
    val angles = orientation.getEulerAnglesYXZ(Vector3f())
    val degrees = 180f / Math.PI.toFloat()
    return CameraPose(
        Vec3f(absolute.x.toFloat(), absolute.y.toFloat(), absolute.z.toFloat()),
        Vec3f(-angles.x * degrees, 180f - angles.y * degrees, angles.z * degrees),
        fov,
    )
}

/** Both attachments use the same local view and projection as the terrain pass. Render thread only. */
internal class SceneWorldPreview(viewport: SceneViewportState, private val scene: Scene) {
    var localView = Matrix4f()
        private set
    val view = WorldPreviewView {
        val eye = Vector3d()
        WorldCameraPreviewFrame(scene.context.worldSpace().cameraPose(viewport.viewMatrix(), eye), worldEye = eye)
    }

    fun copyTo(destination: TextureTarget): Matrix4f? {
        val image = WorldCameraPreviewRenderer.image(view) ?: return null
        val space = scene.context.worldSpace()
        val eye = image.camera.eye
        val q = space.rotation
        localView.rotation(image.camera.orientation().conjugate())
            .translate((space.position.x - eye.x).toFloat(), (space.position.y - eye.y).toFloat(), (space.position.z - eye.z).toFloat())
            .rotate(Quaternionf(q.x, q.y, q.z, q.w))
            .scale(space.scale.x, space.scale.y, space.scale.z)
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
internal fun rememberSceneWorldPreview(viewport: SceneViewportState, scene: Scene): SceneWorldPreview {
    val preview = remember(viewport, scene) { SceneWorldPreview(viewport, scene) }
    DisposableEffect(preview) {
        val connection = WorldSceneBinding.of(scene).attach(preview.view.context)
        WorldCameraPreviewRenderer.add(preview.view)
        onDispose {
            WorldCameraPreviewRenderer.remove(preview.view)
            connection.close()
        }
    }
    return preview
}
