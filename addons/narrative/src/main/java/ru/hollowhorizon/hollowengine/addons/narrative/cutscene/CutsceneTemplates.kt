package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import ru.hollowhorizon.hollowengine.addons.narrative.generated.Lang
import ru.hollowhorizon.hollowengine.common.textures.textureSource
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.client.ui.percent
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterEffect
import ru.hollowhorizon.hollowengine.client.ui.style.UiPaint
import ru.hollowhorizon.hollowengine.client.ui.style.UiProps
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.deg
import java.util.UUID
import ru.hollowhorizon.hollowengine.generated.Assets as CoreAssets

/** Templates are copied into a new document so every component and key stays editable. */
internal object CutsceneTemplates {
    fun blank() = create { AnimationAsset(duration = 5f) }

    fun camera(eye: Vec3f = Vec3f(0f, 1.62f, 0f), rotation: QuatF = QuatF.IDENTITY) = create { surface ->
        cameraOutput(surface, surface.camera("Camera", eye, rotation))
        AnimationAsset(duration = 5f)
    }.copy(playerBackground = false)

    private fun SceneObject.camera(
        name: String, eye: Vec3f, rotation: QuatF, time: Float? = null, viewer: Boolean = true,
    ): SceneCamera {
        val node = requireNotNull(parent).create(name)
        node.localTransform.translate(eye).rotate(rotation)
        val camera = node.addComponent<SceneCamera>()
        val environment = node.addComponent<SceneEnvironment>()
        if (time != null) {
            environment.overrideTime = true
            environment.timeOfDay = time
        }
        node.addComponent<SceneCameraVisibility>().viewer = viewer
        return camera
    }

    fun transition(eye: Vec3f = Vec3f(0f, 1.62f, 0f), rotation: QuatF = QuatF.IDENTITY) = create { surface ->
        val day = surface.camera("Day", eye, rotation, time = 6000f, viewer = false)
        val dusk = surface.camera("Dusk", eye, rotation * QuatF(22f.deg, Vec3f.Y_AXIS), time = 12700f, viewer = false)
        dusk.fov = 38f

        val view = surface.create("View")
        view.addComponent<UiBox>()
        val background = view.addComponent<UiBackground>()
        val material = UiFilterEffect.Shader(
            CoreAssets.Hollowengine.Materials.Transitions.WIPE_ID,
            arguments = mapOf("Progress" to 0f),
            providers = mapOf("ImageA" to view.textureSource(day), "ImageB" to view.textureSource(dusk)),
        )
        SceneStyleModifiers.write(background, UiProps.Background, UiPaint.Shader(material))
        fill(view.addComponent<UiSize>())
        val progress = PropertyAnimationTrack(
            SceneAddress.self(surface.name, view.name), background.componentId, "background.material.arguments.Progress",
            curves = listOf(TrackCurve(keys = listOf(
                CurveKey(2f, 0f, CurveInterpolation.LINEAR),
                CurveKey(4f, 1f, CurveInterpolation.LINEAR),
            ))),
        )
        AnimationAsset(duration = 6f, properties = listOf(progress))
    }.copy(playerBackground = false)

    internal fun cameraOutput(surface: SceneObject, camera: SceneCamera, id: (String) -> UUID = { UUID.randomUUID() }) {
        val image = surface.create("View")
        image.attach(UiImage(provider = image.textureSource(camera)), id("image"))
        fill(image.addComponent<UiSize>(id("size")))
    }

    private fun fill(size: UiSize) {
        SceneStyleModifiers.write(size, UiProps.Width, 100.percent)
        SceneStyleModifiers.write(size, UiProps.Height, 100.percent)
    }

    fun example() = create { surface ->
        val fade = surface.create("Fade")
        val caption = surface.create("Caption")
        widget("fade").applyTo(fade)
        widget("caption").applyTo(caption)
        val opacity = requireNotNull(fade.componentOfType<UiOpacity>())
        val label = requireNotNull(caption.componentOfType<UiText>())
        val target = SceneAddress.self(surface.name, caption.name)
        fun text(at: Float, key: String) = DiscreteKey(at, requireNotNull(AnimationValueTypes.discrete(key)))
        AnimationAsset(
            duration = 5f,
            nodes = listOf(NodeAnimationTrack(
                target = target, property = NodeTrackProperty.ENABLED,
                curves = listOf(TrackCurve(keys = listOf(
                    CurveKey(0f, 0f, CurveInterpolation.CONSTANT),
                    CurveKey(1f, 1f, CurveInterpolation.CONSTANT),
                    CurveKey(4f, 0f, CurveInterpolation.CONSTANT),
                ))),
            )),
            properties = listOf(
                PropertyAnimationTrack(
                    SceneAddress.self(surface.name, fade.name), opacity.componentId, "opacity",
                    curves = listOf(TrackCurve(keys = listOf(
                        CurveKey(2f, 0f, CurveInterpolation.LINEAR),
                        CurveKey(2.5f, 1f, CurveInterpolation.LINEAR),
                        CurveKey(3f, 0f, CurveInterpolation.LINEAR),
                    ))),
                ),
                PropertyAnimationTrack(
                    target, label.componentId, "text",
                    discrete = listOf(text(1f, label.text), text(2.5f, Lang.Hollowengine.Gui.Ide.Cutscene.NEXT_CAPTION)),
                ),
            ),
        )
    }

    private fun create(build: (SceneObject) -> AnimationAsset) = Scene(SceneContext.SERVER_DATA).use { scene ->
        val root = scene.create("cutscene")
        val surface = root.create("Screen")
        surface.attach(UiSurface())
        val animation = build(surface)
        CutsceneAsset(ScenePrefab.capture(root), animation)
    }

    fun widget(name: String): ScenePrefab {
        val path = "/assets/hollowengine-narrative/prefabs/cutscenes/$name.prefab"
        return requireNotNull(javaClass.getResourceAsStream(path)) { "Missing cutscene template $path" }.use(ScenePrefab::read)
    }
}
