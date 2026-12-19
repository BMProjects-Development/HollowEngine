package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.EmbeddedSceneDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.bytes
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.ui.scene.SurfaceResolution
import kotlin.test.*

class SceneUiStageTest : SceneEditorFixture() {
    @Test
    fun `stage renders before UI at the frame aspect and result navigation changes only the shared camera`() = editor {
        val content = EmbeddedSceneDocument.Content(prefabDocument.prefab, AnimationAsset(), Unit)
        val document = object : EmbeddedSceneDocument<Unit>(content, "stage", prefabDocument.encode()) {
            override fun readContent(bytes: ByteArray) = content
            override fun writeContent(content: Content<Unit>) = content.scene.bytes()
        }
        document.use {
            animations.bindPrimary(it)
            preview.sync(vfxDocument, "")
            ui.bounds = UiRect(100f, 20f, 800f, 360f)
            ui.manual = SurfaceResolution(16, 9)
            ui.checker = false
            fun update() = ui.update(time.also { time += 16_666_667L })
            update()
            ui.switch(SurfaceMode.UI)
            update()
            HollowUiSurface().use { panel ->
                panel.setContent { SceneUiCanvas(this@editor) }
                fun commands(): List<UiRenderCommand> {
                    update()
                    val frame = panel.frame(800f, 360f, -1f, -1f, time)
                    return UiCommandRenderer().collect(frame.root, frame.layout)
                }
                val layers = commands().filterIsInstance<DrawRawTextureCommand>()
                assertEquals(listOf(UiTextureAlpha.OPAQUE, UiTextureAlpha.PREMULTIPLIED), layers.map { layer -> layer.alpha })
                assertEquals(UiRect(80f, 0f, 640f, 360f), layers.first().rect)
                ui.zoom = 3f
                val magnified = commands()
                assertEquals(640f, magnified.filterIsInstance<DrawCanvasGlCommand>().first().rect.width)
                assertEquals(1920f, magnified.filterIsInstance<DrawRawTextureCommand>().first().rect.width)
                ui.checker = true
                assertEquals(1, commands().filterIsInstance<DrawRawTextureCommand>().size)
                ui.switch(SurfaceMode.RESULT)
                assertEquals(2, commands().filterIsInstance<DrawCanvasGlCommand>().size)
            }
            val image = assertNotNull(ui.current)
            val press = UiEvent(UiEventKind.PRESS, image.frame.root, button = GLFW.GLFW_MOUSE_BUTTON_RIGHT,
                localX = 400f, localY = 180f)
            val original = preview.viewport.viewpoint()
            ui.press(press)
            ui.drag(press.copy(kind = UiEventKind.DRAG, dragTotalX = 45f, dragTotalY = -30f))
            ui.release(press.copy(kind = UiEventKind.RELEASE))
            val panned = preview.viewport.viewpoint()
            assertNotEquals(original.target, panned.target)
            ui.scroll(press.copy(kind = UiEventKind.SCROLL, scrollY = -1f))
            repeat(60) { preview.advanceCamera(time.also { time += 16_666_667L }) }
            assertTrue(preview.distance < original.distance)
            val result = preview.viewport.viewpoint()
            ui.switch(SurfaceMode.WORLD)
            assertEquals(result, preview.viewport.viewpoint())
            assertFalse(prefabDocument.isModified)
        }
    }
}
