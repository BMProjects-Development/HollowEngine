package ru.hollowhorizon.hollowengine.client.ui.ide.preview

import ru.hollowhorizon.hollowengine.common.textures.textureSource
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.client.render.WorldViewVisibility
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.localCameras
import ru.hollowhorizon.hollowengine.client.ui.inspector.SceneAddressPicker
import ru.hollowhorizon.hollowengine.client.ui.inspector.componentTarget
import ru.hollowhorizon.hollowengine.client.ui.scene.SceneUiHost
import ru.hollowhorizon.hollowengine.api.schema.schema
import ru.hollowhorizon.hollowengine.client.ui.scene.CameraImageRequest
import ru.hollowhorizon.hollowengine.client.ui.style.UiProps
import ru.hollowhorizon.hollowengine.client.ui.percent
import ru.hollowhorizon.hollowengine.client.ui.widgets.viewMatrix
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.eulerRotationXyz
import kotlin.test.*

class SceneCameraTest : UiSceneFixture() {
    @Test
    fun `typed scene references offer only compatible components even in nested and disabled branches`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val stage = scene.create("stage")
            val rig = stage.create("rig")
            val eye = rig.create("camera")
            val day = rig.create("day")
            val night = stage.create("night")
            day.addComponent<SceneCamera>()
            night.addComponent<SceneCamera>()
            night.enabled = false
            val filter = UiSceneView().schema().property("camera").componentTarget
            val matches = SceneAddressPicker.collectOptions(eye, filter)
            assertEquals(listOf(day, night), matches.map { eye.resolveAddress(it.address) })
            assertEquals(5, SceneAddressPicker.collectOptions(eye).size)
            assertTrue(SceneAddressPicker.formatDisplay(eye, eye.targetAddressOf(rig),
                "none", "self", "missing", filter).endsWith("(missing)"))
        }
    }

    @Test
    fun `fixed framing survives resize and explicit sizes respect device limits`() {
        val camera = SceneCamera(width = 1920, height = 1080)
        assertEquals(SurfaceResolution(800, 450), camera.frameSize(800, 900, 4096))
        assertEquals(SurfaceResolution(1280, 720), camera.frameSize(1800, 720, 4096))
        assertEquals(SurfaceResolution(1024, 576), camera.frameSize(2000, 2000, 1024))
        camera.fixedResolution = true
        assertEquals(SurfaceResolution(1920, 1080), camera.frameSize(320, 180, 4096))
        assertNull(camera.frameSize(320, 180, 1024))
        camera.height = 0
        assertNull(camera.frameSize(320, 180, 4096))
    }

    @Test
    fun `a local camera preserves the inline view and cannot borrow its sibling's camera`() {
        Scene(ClientSceneContext()).use { scene ->
            val screen = scene.create("screen")
            val surface = screen.addComponent<UiSurface>()
            val group = screen.create("a")
            val view = group.addComponent<UiSceneView>()
            val other = screen.create("b")
            other.addComponent<UiSceneView>()
            val foreign = other.create("camera").addComponent<SceneCamera>()
            val rig = group.create("rig")
            rig.localTransform.translate(view.cameraPosition)
            val node = rig.create("camera")
            node.localTransform.rotate(eulerRotationXyz(view.cameraRotation))
            val camera = node.addComponent<SceneCamera>()
            assertEquals(listOf(node), group.localCameras())
            val shot = assertNotNull(camera.capture(SurfaceResolution(640, 360)))
            assertTrue(view.viewMatrix().equals(shot.view, 1e-5f))
            SceneUiHost().use { host ->
                host.show("test", surface)
                assertTrue(host.draw().textureRequests.isEmpty())
                view.camera = foreign
                assertNull(view.localCamera())
                view.camera = camera
                assertSame(camera, view.localCamera())
                assertEquals(1, host.draw().textureRequests.size)
                node.remove()
                assertNull(view.localCamera())
                assertNotNull(view.refAddress("camera"))
                assertTrue(host.draw().textureRequests.isEmpty())
            }
        }
    }

    @Test
    fun `an invisible image group retains the camera dimensions without requesting a draw`() {
        Scene(ClientSceneContext()).use { scene ->
            val stage = scene.create("stage")
            val camera = stage.create("eye").addComponent<SceneCamera>()
            val screen = stage.create("screen")
            val surface = screen.addComponent<UiSurface>()
            val group = screen.create("group")
            group.addComponent<UiBox>()
            val opacity = group.addComponent<UiOpacity>()
            val image = group.create("image")
            image.attach(UiImage(provider = image.textureSource(camera)))
            for (node in listOf(group, image)) {
                val size = node.addComponent<UiSize>()
                SceneStyleModifiers.write(size, UiProps.Width, 100.percent)
                SceneStyleModifiers.write(size, UiProps.Height, 100.percent)
            }
            SceneUiHost().use { host ->
                host.show("test", surface)
                fun output() = host.draw().let { frame ->
                    assertIs<CameraImageRequest>(frame.textureRequests.values.single()).output(frame)
                }
                val visible = assertNotNull(output())
                assertTrue(visible.visible)
                assertEquals(320f, visible.bounds.width)
                SceneStyleModifiers.write(opacity, UiProps.Opacity, 0f)
                assertEquals(visible.copy(visible = false), output())
                SceneStyleModifiers.write(opacity, UiProps.Opacity, 0.5f)
                assertEquals(visible, output())
            }
        }
    }

    @Test
    fun `camera follows its rig with its own environment and clipping planes`() {
        Scene(ClientSceneContext()).use { scene ->
            val rig = scene.create("rig")
            val camera = rig.create("eye").addComponent<SceneCamera>()
            val environment = requireNotNull(camera.sceneObject).addComponent<SceneEnvironment>()
            environment.overrideTime = true
            environment.timeOfDay = 25000f
            environment.weather = SceneWeather.RAIN
            rig.localTransform.translate(3f, 4f, 5f)
            val size = SurfaceResolution(640, 360)
            camera.near = 0.25f
            camera.far = 80f
            val shot = assertNotNull(camera.capture(size))
            val frame = shot.worldFrame()
            assertEquals(Vec3f(3f, 4f, 5f), frame.pose.position)
            assertEquals(WorldPreviewEnvironment(1000L, WorldPreviewWeather.RAIN), frame.environment)
            val projection = shot.lens.projection()
            assertEquals(-1f, projection.transformProject(Vector3f(0f, 0f, -0.25f)).z, 1e-5f)
            assertEquals(1f, projection.transformProject(Vector3f(0f, 0f, -80f)).z, 1e-5f)
            camera.far = camera.near
            assertNull(camera.capture(size))
        }
    }

    @Test
    fun `environment and visibility require a camera on the same node`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val parent = scene.create("rig")
            parent.addComponent<SceneCamera>()
            val eye = parent.create("eye")
            val settings = listOf(SceneEnvironment::class.java, SceneCameraVisibility::class.java)
            settings.forEach { assertNotNull(ComponentHierarchy.attachmentProblem(eye, it)) }
            val camera = eye.addComponent<SceneCamera>()
            settings.forEach { assertNull(ComponentHierarchy.attachmentProblem(eye, it)) }
            eye.addComponent<SceneEnvironment>()
            eye.addComponent<SceneCameraVisibility>()
            settings.forEach { assertNotNull(ComponentHierarchy.attachmentProblem(eye, it)) }
            assertNotNull(ComponentHierarchy.removalProblem(eye, camera.componentId))
        }
    }

    @Test
    fun `two cameras keep separate settings through animation and reverse seeks`() {
        Scene(ClientSceneContext()).use { scene ->
            val rig = scene.create("rig")
            val day = rig.addComponent<SceneCamera>()
            rig.addComponent<SceneEnvironment> { overrideTime = true; timeOfDay = 6000f }
            rig.addComponent<SceneCameraVisibility> { viewer = false }
            val eye = rig.create("eye")
            val night = eye.addComponent<SceneCamera>()
            fun sample(camera: SceneCamera) = assertNotNull(camera.capture(SurfaceResolution(640, 360))).worldFrame()
            val first = sample(day)
            assertEquals(WorldPreviewEnvironment(6000), first.environment)
            assertEquals(WorldViewVisibility(viewer = false), first.visibility)
            assertNull(sample(night).environment)
            assertEquals(WorldViewVisibility.ALL, sample(night).visibility)
            val sky = eye.addComponent<SceneEnvironment> {
                overrideTime = true
                timeOfDay = 18000f
                weather = SceneWeather.THUNDER
            }
            val filter = eye.addComponent<SceneCameraVisibility> { otherPlayers = false; otherEntities = false }
            val second = sample(night)
            assertEquals(WorldPreviewEnvironment(18000, WorldPreviewWeather.THUNDER), second.environment)
            assertEquals(WorldViewVisibility(otherPlayers = false, otherEntities = false), second.visibility)
            val toggle = listOf(TrackCurve(keys = listOf(CurveKey(0f, 1f), CurveKey(0.5f, 0f))))
            val target = SceneAddress.self(eye.name)
            val clip = AnimationAsset(properties = listOf(
                PropertyAnimationTrack(target, sky.componentId, ComponentFields.ENABLED_PROPERTY, toggle),
                PropertyAnimationTrack(target, filter.componentId, "world", toggle),
                PropertyAnimationTrack(target, filter.componentId, "npcs", toggle),
                PropertyAnimationTrack(target, filter.componentId, "sceneObjects", toggle),
            ))
            val playback = AnimationScenePlayer()
            fun seek(seconds: Float): WorldCameraPreviewFrame {
                playback.apply(rig, null, listOf(AnimationMoment(clip, seconds, 1f)))
                return sample(night)
            }
            val dark = seek(0.75f)
            assertFalse(night.needsWorldChunks)
            assertNull(dark.environment)
            assertEquals(second.visibility.copy(npcs = false, sceneObjects = false, world = false), dark.visibility)
            assertEquals(first.environment, sample(day).environment)
            assertEquals(first.visibility, sample(day).visibility)
            assertEquals(second.environment, seek(0f).environment)
            assertEquals(second.visibility, sample(night).visibility)
            assertTrue(night.needsWorldChunks)
            playback.clear()
            eye.setComponentEnabled(filter.componentId, false)
            assertEquals(WorldViewVisibility.ALL, sample(night).visibility)
        }
    }
}
