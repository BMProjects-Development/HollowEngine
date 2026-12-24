package ru.hollowhorizon.hollowengine.client.ui.ide.preview

import net.minecraft.world.level.Level
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.client.render.WorldViewVisibility
import ru.hollowhorizon.hollowengine.common.scene.SceneCamera
import ru.hollowhorizon.hollowengine.common.scene.SceneCameraVisibility
import ru.hollowhorizon.hollowengine.common.scene.SceneEnvironment
import ru.hollowhorizon.hollowengine.common.scene.SceneWeather
import ru.hollowhorizon.hollowengine.common.scene.componentOfType
import ru.hollowhorizon.hollowengine.common.ui.scene.SurfaceResolution
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import kotlin.math.roundToLong

data class CameraLens(val fov: Float, val near: Float, val far: Float, val aspect: Float) {
    fun projection(): Matrix4f {
        val degrees = fov.takeIf(Float::isFinite)?.coerceIn(1f, 179f) ?: 50f
        return Matrix4f().perspective(Math.toRadians(degrees.toDouble()).toFloat(), aspect, near, far)
    }
}

internal data class SceneCameraFrame(
    val view: Matrix4f, val eye: Vec3f, val lens: CameraLens, val size: SurfaceResolution, val camera: SceneCamera,
)

internal fun SceneCamera.capture(size: SurfaceResolution): SceneCameraFrame? {
    val node = sceneObject ?: return null
    if (!isActive || !node.isVisible || !validClipRange) return null
    val transform = node.worldTransform
    val eye = transform.getTranslation()
    val q = transform.getRotation()
    val view = Matrix4f().rotation(Quaternionf(q.x, q.y, q.z, q.w).normalize().conjugate())
        .translate(-eye.x, -eye.y, -eye.z)
    if (!view.isFinite) return null
    val aspect = if (matchViewport && !fixedResolution) size.width.toFloat() / size.height else width.toFloat() / height
    val lens = CameraLens(fov, near, far, aspect)
    return SceneCameraFrame(view, eye, lens, size, this)
}

internal fun SceneCameraFrame.worldFrame(): WorldCameraPreviewFrame {
    val node = requireNotNull(camera.sceneObject)
    val absolute = Vector3d()
    val pose = node.scene.context.worldSpace().cameraPose(view, absolute, lens.fov)
    val overrides = node.componentOfType<SceneEnvironment>()?.takeIf { it.isActive }?.let {
        val weather = when (it.weather) {
            SceneWeather.INHERIT -> null
            SceneWeather.CLEAR -> WorldPreviewWeather.CLEAR
            SceneWeather.RAIN -> WorldPreviewWeather.RAIN
            SceneWeather.THUNDER -> WorldPreviewWeather.THUNDER
        }
        val time = it.timeOfDay.takeIf { time -> it.overrideTime && time.isFinite() }?.roundToLong()?.mod(Level.TICKS_PER_DAY.toLong())
        if (time == null && weather == null) null else WorldPreviewEnvironment(time, weather)
    }
    val visibility = node.componentOfType<SceneCameraVisibility>()?.takeIf { it.isActive }?.let {
        WorldViewVisibility(it.viewer, it.otherPlayers, it.npcs, it.otherEntities, it.sceneObjects, world = it.world)
    } ?: WorldViewVisibility.ALL
    return WorldCameraPreviewFrame(pose, overrides, worldEye = absolute, lens = lens, camera = camera, visibility = visibility)
}
