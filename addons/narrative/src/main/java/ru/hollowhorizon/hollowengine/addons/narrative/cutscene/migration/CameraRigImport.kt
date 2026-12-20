package ru.hollowhorizon.hollowengine.addons.narrative.cutscene.migration

import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.CutsceneAsset
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.CutsceneBasis
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.CutscenePlacement
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.CutsceneTemplates
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSurface
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.deg
import java.util.UUID
import kotlin.math.abs

/** Imports the v4 tree directly, without a client, a timeline or a running scene. */
internal object CameraRigImport {
    const val TRANSLATION = "camera.translation"
    const val ROTATION = "camera.rotation"
    const val FOV = "camera.fov"
    private const val TIME = "world.environment.time_of_day"
    private const val WEATHER = "world.environment.weather"

    private fun id(role: String) = UUID.nameUUIDFromBytes("hollowengine:cutscene/camera/$role".toByteArray())

    fun convert(data: CutsceneData): CutsceneAsset = Scene(SceneContext.SERVER_DATA).use { scene ->
        val tracks = data.tracks()
        val root = scene.create("cutscene")
        val mount = root.create("Camera")
        mount.localTransform.rotate(QuatF(180f.deg, Vec3f.Y_AXIS))
        val camera = mount.addComponent<SceneCamera>(id("camera")) {
            fov = 70f
            matchViewport = true
        }
        val surface = root.create("Screen")
        surface.attach(UiSurface(), id("surface"))
        CutsceneTemplates.cameraOutput(surface, camera, ::id)

        val target = SceneAddress.self(mount.name)
        val nodes = buildList {
            tracks[TRANSLATION]?.let {
                add(NodeAnimationTrack(target = target, property = NodeTrackProperty.POSITION,
                    curves = it.channels("X", "Y", "Z"), editing = it.editing))
            }
            tracks[ROTATION]?.let {
                val quaternion = it.rotationMode == "quaternion"
                add(NodeAnimationTrack(target = target, property = NodeTrackProperty.ROTATION,
                    curves = if (quaternion) it.channels("X", "Y", "Z", "W") else it.channels("Pitch", "Yaw", "Roll"),
                    rotationChannels = if (quaternion) RotationChannels.VIEW_QUATERNION else RotationChannels.VIEW_EULER,
                    editing = it.editing))
            }
        }
        val properties = buildList {
            tracks[FOV]?.let {
                add(PropertyAnimationTrack(target, camera.componentId, SceneCamera::fov.name,
                    curves = it.channels("FOV"), editing = it.editing))
            }
            val time = tracks[TIME]
            val weather = tracks[WEATHER]
            if (time != null || weather != null) {
                val node = root.create("Environment")
                val address = SceneAddress.self(node.name)
                val environment = node.addComponent<SceneEnvironment>(id("environment"))
                camera.environment = environment
                if (time != null) {
                    val curves = time.channels("Time")
                    environment.overrideTime = curves.any { it.visible }
                    add(PropertyAnimationTrack(address, environment.componentId, SceneEnvironment::timeOfDay.name,
                        curves = curves, editing = time.editing))
                }
                weather?.weatherTrack(environment, address)?.let(::add)
            }
        }
        val origin = data.origin
        CutsceneAsset(
            ScenePrefab.capture(root), AnimationAsset(duration = data.duration.coerceAtLeast(0.1f), nodes = nodes, properties = properties),
            CutscenePlacement(offset = CutsceneBasis.atYaw(origin.x, origin.y, origin.z, origin.yaw)), playerBackground = false,
        )
    }

    private fun CutsceneData.tracks(): Map<String, CutscenePropertyData> {
        val result = mutableMapOf<String, CutscenePropertyData>()
        fun visit(node: CutsceneNodeData) {
            if (node.kind == CutsceneNodeKind.GROUP) return node.children.forEach(::visit)
            val property = node.property ?: return
            if (property.curves.none { it.keyframes.isNotEmpty() }) return
            val supported = when (node.id) {
                TRANSLATION -> property.type == "translation"
                ROTATION -> property.type == "rotation"
                FOV -> property.type == "float"
                TIME -> property.type == "time_of_day"
                WEATHER -> property.type == "weather"
                else -> false
            }
            if (!supported || result.putIfAbsent(node.id, property) != null)
                HollowEngine.LOGGER.warn("Skipping unsupported or duplicate camera track '{}' in '{}'", node.id, name)
        }
        nodes.forEach(::visit)
        return result
    }

    private val CutscenePropertyData.editing get() = TrackEditing(visible, locked)

    private fun CutscenePropertyData.channels(vararg names: String): List<TrackCurve> =
        names.mapIndexedNotNull { index, name ->
            // Some v4 lens tracks used the author's display name as their only channel name.
            val curve = curves.firstOrNull { it.channel == name }
                ?: curves.singleOrNull()?.takeIf { names.size == 1 }
                ?: return@mapIndexedNotNull null
            if (curve.keyframes.isEmpty()) return@mapIndexedNotNull null
            val keys = curve.keyframes.sortedBy { it.time }
            TrackCurve(index, curve.visible, keys.mapIndexed { i, key ->
                key.convert(keys.getOrNull(i - 1), keys.getOrNull(i + 1))
            })
        }

    private fun CutsceneKeyData.convert(previous: CutsceneKeyData?, next: CutsceneKeyData?): CurveKey {
        val mode = when (handles) {
            "mirrored" -> CurveHandleMode.MIRRORED
            "aligned" -> CurveHandleMode.ALIGNED
            "free" -> CurveHandleMode.FREE
            else -> CurveHandleMode.AUTO
        }
        val interpolation = when (interpolation) {
            "constant" -> CurveInterpolation.CONSTANT
            "linear" -> CurveInterpolation.LINEAR
            else -> CurveInterpolation.BEZIER
        }
        val tangents = if (mode == CurveHandleMode.AUTO) CurveTangents.automatic(
            previous?.time, previous?.value, time, value, next?.time, next?.value,
        ) else CurveTangents(inTime, inValue, outTime, outValue)
        return CurveKey(time, value, interpolation,
            tangents.inTime, tangents.inValue, tangents.outTime, tangents.outValue, mode)
    }

    private val weatherValues = mapOf(0f to SceneWeather.CLEAR, 1f to SceneWeather.RAIN, 2f to SceneWeather.THUNDER)

    private fun CutscenePropertyData.weatherTrack(environment: SceneEnvironment, address: SceneAddress): PropertyAnimationTrack? {
        val curve = curves.firstOrNull { it.channel == "Weather" && it.keyframes.isNotEmpty() } ?: return null
        val keys = curve.keyframes.sortedBy { it.time }
        val field = ComponentFields.animatable(environment).single { it.name == SceneEnvironment::weather.name }
        fun weather(value: Float) = weatherValues.minBy { abs(it.key - value) }.value
        if (curve.visible) environment.weather = weather(keys.first().value)
        return PropertyAnimationTrack(
            address, environment.componentId, field.name,
            discrete = keys.map { key ->
                DiscreteKey(key.time, requireNotNull(AnimationValueTypes.discrete(weather(key.value), field.schema)))
            },
            discreteVisible = curve.visible, editing = editing,
        )
    }
}
