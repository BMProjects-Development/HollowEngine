package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorNotAnimated
import ru.hollowhorizon.hollowengine.common.ui.scene.SurfaceResolution
import ru.hollowhorizon.hollowengine.common.ui.scene.TextureContext
import ru.hollowhorizon.hollowengine.common.ui.scene.TextureProvider
import kotlin.math.roundToInt

/** Node-local -Z is forward. FOV is vertical in degrees, clipping distances are in scene units. */
@Registerable
@Syncable
@SerialName("hollowengine:camera")
@EditorCategory("hollowengine.gui.component_categories.environment")
@EditorIcon("hollowengine:textures/gui/icons/camera.svg")
@ExcludesComponent(SceneCamera::class)
class SceneCamera(
    var fov: Float = 50f,
    var near: Float = 0.05f,
    var far: Float = 1024f,
    @EditorNotAnimated var width: Int = 1920,
    @EditorNotAnimated var height: Int = 1080,
    @EditorNotAnimated var fixedResolution: Boolean = false,
    @EditorNotAnimated var matchViewport: Boolean = false,
) : Component(), TextureProvider {
    override val textureOutputs get() = COLOR
    val validClipRange get() = near.isFinite() && far.isFinite() && near > 0f && far > near
    override fun texture(output: String, context: TextureContext) = if (output in COLOR) context.camera(this) else null

    /** With adaptive resolution, width and height define only the aspect ratio. */
    fun frameSize(outputWidth: Int, outputHeight: Int, limit: Int): SurfaceResolution? {
        if (width <= 0 || height <= 0 || outputWidth <= 0 || outputHeight <= 0 || limit <= 0) return null
        if (fixedResolution) return SurfaceResolution(width, height).takeIf { maxOf(width, height) <= limit }
        if (matchViewport) {
            val scale = minOf(1.0, limit.toDouble() / maxOf(outputWidth, outputHeight))
            return SurfaceResolution((outputWidth * scale).roundToInt().coerceAtLeast(1),
                (outputHeight * scale).roundToInt().coerceAtLeast(1))
        }
        val scale = minOf(minOf(outputWidth, limit).toDouble() / width, minOf(outputHeight, limit).toDouble() / height)
        return SurfaceResolution((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
    }

    private companion object {
        val COLOR = setOf("color")
    }
}

enum class SceneWeather { INHERIT, CLEAR, RAIN, THUNDER }

/** Optional per-camera overrides. Time is measured in ticks since the beginning of the day. */
@Registerable
@Syncable
@SerialName("hollowengine:environment")
@EditorCategory("hollowengine.gui.component_categories.environment")
@EditorIcon("hollowengine:textures/gui/icons/view/preview.svg")
@RequiresComponent(SceneCamera::class)
@ExcludesComponent(SceneEnvironment::class)
class SceneEnvironment(
    var overrideTime: Boolean = false,
    var timeOfDay: Float = 6000f,
    var weather: SceneWeather = SceneWeather.INHERIT,
) : Component()

/** Filters a world camera's output without changing simulation or screen layers. */
@Registerable
@Syncable
@SerialName("hollowengine:camera_visibility")
@EditorCategory("hollowengine.gui.component_categories.environment")
@EditorIcon("hollowengine:textures/gui/icons/view/preview.svg")
@RequiresComponent(SceneCamera::class)
@ExcludesComponent(SceneCameraVisibility::class)
class SceneCameraVisibility(
    var viewer: Boolean = true,
    var otherPlayers: Boolean = true,
    var npcs: Boolean = true,
    var otherEntities: Boolean = true,
    var sceneObjects: Boolean = true,
    var world: Boolean = true,
) : Component()

/** Remote entities still need tracking even in shots with a transparent background. */
val SceneCamera.needsWorldChunks: Boolean
    get() {
        val filter = sceneObject?.componentOfType<SceneCameraVisibility>() ?: return true
        return filter.world || filter.otherPlayers || filter.npcs || filter.otherEntities
    }

/** Linear gain for spatial audio. The camera does not need a visible texture consumer. */
@Registerable
@Syncable
@SerialName("hollowengine:audio_listener")
@EditorCategory("hollowengine.gui.component_categories.environment")
@EditorIcon("hollowengine:textures/gui/icons/vfx/node_sound.svg")
@RequiresComponent(SceneCamera::class)
@ExcludesComponent(AudioListener::class)
class AudioListener(var volume: Float = 1f) : Component()

fun SceneObject.listenerVolume(): Float? {
    if (spatialScope != null || !isActive || componentOfType<SceneCamera>() == null) return null
    val volume = componentOfType<AudioListener>()?.volume ?: return null
    return if (volume.isFinite()) volume.coerceAtLeast(0f) else 0f
}

internal fun Scene.forEachAudioListener(visit: (SceneObject, Float) -> Unit) {
    for ((owner, _) in activeBindings(AudioListener::class)) {
        if (owner is SceneObject) owner.listenerVolume()?.let { visit(owner, it) }
    }
}
