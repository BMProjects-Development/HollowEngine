package ru.hollowhorizon.hollowengine.client.ui.ide.preview

import ru.hollowhorizon.hollowengine.common.textures.textureSource
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.percent
import ru.hollowhorizon.hollowengine.client.ui.scene.*
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterEffect
import ru.hollowhorizon.hollowengine.client.ui.style.UiPaint
import ru.hollowhorizon.hollowengine.client.ui.style.UiProps
import ru.hollowhorizon.hollowengine.common.events.client.render.PlayerViewEvent
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import kotlin.test.*

class PlayerViewTest : UiSceneFixture() {
    @Test
    fun `a player frame consumer wins regardless of presentation order`() {
        val view = PlayerViewEvent()
        assertTrue(view.shouldRender)
        view.replacePlayerView()
        assertFalse(view.shouldRender)
        view.requirePlayerView()
        assertTrue(view.shouldRender)
        view.replacePlayerView()
        assertTrue(view.shouldRender)
        assertTrue(PlayerViewEvent().shouldRender)
    }

    @Test
    fun `a hidden viewport still serves an explicit world capture for just the requested frame`() {
        val capture = PlayerViewEvent(visible = false)
        assertFalse(capture.shouldRender)
        capture.requirePlayerView()
        assertTrue(capture.shouldRender)
        assertFalse(PlayerViewEvent(visible = false).shouldRender)
    }

    @Test
    fun `a disabled camera needs fallback only while its image is visible`() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("stage")
            val eye = root.create("eye")
            val camera = eye.addComponent<SceneCamera>()
            val screen = root.create("screen")
            val surface = screen.addComponent<UiSurface>()
            val image = screen.create("image")
            image.attach(UiImage(provider = image.textureSource(camera)))
            val size = image.addComponent<UiSize>()
            SceneStyleModifiers.write(size, UiProps.Width, 100.percent)
            SceneStyleModifiers.write(size, UiProps.Height, 100.percent)
            val opacity = image.addComponent<UiOpacity>()
            eye.enabled = false
            SceneUiHost().use { host ->
                host.show("test", surface)
                fun presentation() = host.draw().also { it.prepareCameraImages(320, 180) }.cameraPresentation()
                assertEquals(CameraPresentation.UNAVAILABLE, presentation())
                SceneStyleModifiers.write(opacity, UiProps.Opacity, 0f)
                assertEquals(CameraPresentation.NONE, presentation())
                SceneStyleModifiers.write(opacity, UiProps.Opacity, 0.1f)
                assertEquals(CameraPresentation.UNAVAILABLE, presentation())
            }
        }
    }

    @Test
    fun `a UI source stays local while a connected scene color requests the player before drawing`() {
        val path = "test:materials/player_view.post"
        val source = ShaderNodeLibrary.defaultPost()
        val color = ShaderGraphNode("world", "hollowengine:input/scene_color")
        val graph = source.copy(nodes = source.nodes + color)
        try {
            ShaderMaterials.changed(path, graph)
            Scene(ClientSceneContext()).use { scene ->
                val screen = scene.create("screen")
                val surface = screen.addComponent<UiSurface>()
                val image = screen.create("box")
                image.addComponent<UiBox>()
                image.attach(UiFilter(effect = UiFilterEffect.Shader(path), backdrop = true))
                SceneUiHost().use { host ->
                    host.show("test", surface)
                    host.draw().requestPlayerInputs()
                    assertFalse(WorldPostInputs.pending)
                    ShaderMaterials.changed(path, graph.copy(links = listOf(
                        ShaderGraphLink(color.id, "RGB", "output", PostOutputs.COLOR),
                    )))
                    host.draw().requestPlayerInputs()
                    assertTrue(WorldPostInputs.pending)
                }
            }
        } finally {
            ShaderMaterials.changed(path, null)
            WorldPostInputs.clear()
        }
    }

    @Test
    fun `live background and filter inputs honor conditions before merging shared cameras and on reload`() {
        val path = "test:materials/transition.post"
        val file = requireNotNull(javaClass.getResource("/assets/hollowengine/materials/transitions/wipe.post"))
        val graph = ShaderGraphFormat.read(file.readText())
        ShaderMaterials.changed(path, graph)
        try {
            Scene(ClientSceneContext()).use { scene ->
                val root = scene.create("stage")
                val a = root.create("a").addComponent<SceneCamera>()
                val b = root.create("b").addComponent<SceneCamera>()
                val screen = root.create("screen")
                val surface = screen.addComponent<UiSurface>()
                val box = screen.create("box")
                box.addComponent<UiBox>()
                val size = box.addComponent<UiSize>()
                SceneStyleModifiers.write(size, UiProps.Width, 100.percent)
                SceneStyleModifiers.write(size, UiProps.Height, 100.percent)
                val background = box.addComponent<UiBackground>()
                val inputs = mapOf("ImageA" to box.textureSource(a), "ImageB" to box.textureSource(b))
                fun material(p: Float) = UiFilterEffect.Shader(path, mapOf("Progress" to p), providers = inputs)
                fun progress(p: Float) = SceneStyleModifiers.write(background, UiProps.Background, UiPaint.Shader(material(p)))
                progress(0f)
                SceneUiHost().use { host ->
                    host.show("test", surface)
                    fun cameras() = buildList { host.draw().forEachVisibleWorldCamera { add(it) } }
                    assertEquals(listOf(a), cameras())
                    progress(0.5f)
                    assertEquals(listOf(a, b), cameras())
                    progress(1f)
                    assertEquals(listOf(b), cameras())
                    box.attach(UiFilter(effect = material(0f)))
                    assertEquals(setOf(a, b), cameras().toSet())
                    progress(0f)
                    assertEquals(listOf(a), cameras())
                    ShaderMaterials.changed(path, graph.copy(properties = graph.properties.map { it.copy(conditions = emptyList()) }))
                    assertEquals(listOf(a, b), cameras())
                    ShaderMaterials.changed(path, graph.copy(properties = graph.properties.filter { it.type != ShaderType.TEXTURE }))
                    assertTrue(cameras().isEmpty())
                }
            }
        } finally {
            ShaderMaterials.changed(path, null)
        }
    }
}
