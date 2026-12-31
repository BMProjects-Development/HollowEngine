package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import ru.hollowhorizon.hollowengine.common.textures.textureSource
import org.joml.Vector3f
import org.junit.jupiter.api.io.TempDir
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.*
import ru.hollowhorizon.hollowengine.client.ui.ide.componentTypeItems
import ru.hollowhorizon.hollowengine.client.ui.inspector.ComponentLabels
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.layout.shownRect
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileDrag
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterEffect
import ru.hollowhorizon.hollowengine.client.ui.style.UiProps
import ru.hollowhorizon.hollowengine.client.ui.widgets.viewMatrix
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSize
import ru.hollowhorizon.hollowengine.common.vfx.keyString
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.test.*

abstract class SceneEditorFixture : UiSceneFixture() {
    internal fun editor(test: SceneEditorState.() -> Unit) {
        val bytes = Scene(SceneContext.SERVER_DATA).use { scene ->
            val root = scene.create("source")
            root.attach(UiSurface(SurfaceResolution(320, 180)))
            val target = root.control("target")
            val label = root.control("label")
            label.addComponent<UiAnchor>().target = target
            label.attach(UiInputTransparent())
            val action = target.componentOfType<UiAction>()!!
            action.action = SurfaceAction.TOGGLE
            action.target = label
            label.attach(UiFilter())
            label.attach(UiFilter(order = 1))
            ScenePrefab.capture(root).bytes()
        }
        HollowIdePrefabDocument(bytes).use { document ->
            val state = SceneEditorState(document, HollowIdeVfxDocument(document), false)
            try {
                state.test()
            } finally {
                state.ui.close()
                state.animations.close()
                state.preview.close()
            }
        }
    }
}

class SceneUiEditorTest : SceneEditorFixture() {
    @Test
    fun `returning to each spatial view and canvas restores its own framing`() = editor {
        assertTrue(dropUiAsset(this, root, HollowIdeFileDrag("assets/test/models/robot.gltf")))
        val view = assertNotNull(root.child("robot"))
        preview.sync(vfxDocument, assetPath)
        val camera = assertNotNull(preview.node(view.address)?.componentOfType<UiSceneView>())
        val original = camera.cameraPosition
        ui.zoom = 2f
        ui.switch(SurfaceMode.RESULT)
        ui.zoom = 0.75f
        ui.switch(SurfaceMode.WORLD)
        preview.yaw = 75f
        preview.targetX = 12f
        val world = preview.viewport.viewpoint()
        ui.switch(SurfaceMode.VIEW, view = view)
        preview.yaw = -20f
        preview.targetY = 4f
        val local = preview.viewport.viewpoint()
        ui.switch(SurfaceMode.UI)
        assertEquals(2f, ui.zoom)
        ui.switch(SurfaceMode.RESULT)
        assertEquals(0.75f, ui.zoom)
        ui.switch(SurfaceMode.WORLD)
        assertEquals(world, preview.viewport.viewpoint())
        ui.switch(SurfaceMode.VIEW, view = view)
        assertEquals(local, preview.viewport.viewpoint())
        assertEquals(original, camera.cameraPosition)
    }

    @Test
    fun `relocating a stage updates the primary clip even with a companion selected and preserves unresolved keys`(
        @TempDir dir: Path,
    ) = editor {
        val path = dir.resolve("gesture.anim")
        val track = NodeAnimationTrack("target", NodeTrackProperty.POSITION, target = SceneAddress.self("target"))
        val id = root.child("target")!!.configEntry<UiButton>()!!.key
        val field = PropertyAnimationTrack(track.target, id, "label",
            discrete = listOf(DiscreteKey(0f, AnimationValueTypes.discrete("Hi")!!)))
        val asset = AnimationAsset(nodes = listOf(track.copy(target = null)), properties = listOf(field),
            clips = listOf(AnimationClipPlacement(clip = "test:wave.anim", target = track.target)))
        val original = AnimationFormat.write(asset)
        Files.write(path, original)
        val content = EmbeddedSceneDocument.Content(prefabDocument.prefab, asset, Unit)
        val doc = object : EmbeddedSceneDocument<Unit>(content, "stage", prefabDocument.encode()) {
            override fun readContent(bytes: ByteArray) = content
            override fun writeContent(content: Content<Unit>) = AnimationFormat.write(content.animation)
        }
        doc.use {
            val hierarchy = doc.prefabDocument
            val state = SceneEditorState(hierarchy, HollowIdeVfxDocument(hierarchy), false)
            try {
                state.animations.bindPrimary(doc)
                state.animations.select(SceneAnimOption("gesture", path.toString(), "test:gesture.anim", true))
                val target = hierarchy.root.child("target")!!
                val before = target.address
                assertTrue(state.relocate(target, before.withLastSegment("other")) {
                    state.vfxDocument.renameNode(before, "other")
                })
                val updated = doc.timeline.animation
                val dest = SceneAddress.self("other")
                assertEquals(dest, updated.clips.single().target)
                assertEquals(dest, updated.nodes.single().target)
                assertEquals(dest, updated.properties.single().target)
                assertEquals(id, updated.properties.single().componentId)
                assertTrue(doc.missingTargets.isEmpty())
                assertEquals(asset, state.animations.document!!.animation)
                assertFalse(state.animations.saveIfModified())
                assertContentEquals(original, Files.readAllBytes(path))
                assertTrue(doc.history.undo())
                assertEquals(asset, doc.timeline.animation)
                assertNotNull(hierarchy.root.child("target"))
                assertFalse(doc.history.canUndo)
                doc.timeline.edit { it.copy(properties = listOf(field.copy(componentId = UUID.randomUUID()))) }
                assertContains(doc.missingTargets.single(), "label")
                assertEquals(1, doc.timeline.animation.properties.single().discrete.size)
                assertTrue(doc.history.undo())
                assertTrue(doc.missingTargets.isEmpty())
            } finally {
                state.ui.close()
                state.animations.close()
                state.preview.close()
            }
        }
    }

    @Test
    fun `the hierarchy records node switches without changing the prefab`(@TempDir dir: Path) = editor {
        frame()
        val node = assertNotNull(root.child("label"))
        val path = dir.resolve("switch.anim")
        Files.write(path, AnimationFormat.write(AnimationAsset(duration = 2f)))
        val option = SceneAnimOption("switch", path.toString(), "test:switch.anim", true)
        animations.select(option)
        val session = assertNotNull(animations.session)
        session.timeline.isRecording = true
        session.timeline.applyCurrentTime(0.6f)
        val before = prefabDocument.encode()
        assertTrue(setNodeEnabled(node.address, false))
        assertTrue(assertNotNull(animations.document).isModified)
        assertFalse(prefabDocument.isModified)
        assertFalse(vfxDocument.isModified)
        val track = assertNotNull(animations.document).animation.nodes.single()
        assertEquals(NodeTrackProperty.ENABLED, track.property)
        assertEquals(listOf(0f to 1f, 0.6f to 0f), track.curves.single().keys.map { it.time to it.value })
        assertTrue(setNodeEnabled(node.address, true))
        assertEquals(2, animations.document!!.animation.nodes.single().curves.single().keys.size)
        assertTrue(session.timeline.history.undo())
        assertFalse(session.isBoneShown(session.addressFor(node, root)))
        animations.saveIfModified()
        assertFalse(prefabDocument.isModified)
        assertTrue(session.timeline.history.redo())
        assertFalse(prefabDocument.isModified)
        assertTrue(session.timeline.history.undo())
        animations.select(option)
        val reopened = assertNotNull(animations.session)
        reopened.timeline.applyCurrentTime(0.7f)
        assertFalse(reopened.isBoneShown(reopened.addressFor(node, root)))
        assertContentEquals(before, prefabDocument.encode())
    }

    @Test
    fun `prefab edits and animation edits have independent save points in one history`() = editor {
        val history = prefabDocument.history
        val anim = HollowIdeAnimationDocument(AnimationFormat.write(AnimationAsset(duration = 2f)), history = history)
        val node = assertNotNull(root.child("label"))
        assertTrue(vfxDocument.setNodeEnabled(node.address, false))
        anim.edit { it.copy(duration = 4f) }
        anim.markSaved()
        assertTrue(prefabDocument.isModified)
        assertTrue(history.undo())
        assertTrue(anim.isModified)
        assertTrue(prefabDocument.isModified)
        vfxDocument.markSaved()
        assertTrue(history.undo())
        assertTrue(prefabDocument.isModified)
        assertTrue(history.redo())
        assertFalse(prefabDocument.isModified)
        assertTrue(history.redo())
        assertFalse(anim.isModified)
        assertFalse(prefabDocument.isModified)
    }

    @Test
    fun `node name keeps focus until enter or blur and escape cancels the draft`() = editor {
        val node = root.child("target")!!
        selectNode(node.address)
        val before = prefabDocument.history.position
        HollowUiSurface().use { panel ->
            panel.setContent { sceneEditorInspectorTarget(this@editor, "scene")?.headerContent?.invoke() }
            fun redraw() = panel.frame(360f, 90f, -1f, -1f, time.also { time += 16_000_000 })
            fun type(text: String) {
                redraw()
                panel.runtime.focus("scene-node-name-${node.address.keyString()}")
                panel.runtime.keyPressed(GLFW.GLFW_KEY_END, 0, 0)
                for (char in text) {
                    assertTrue(panel.runtime.charTyped(char, 0))
                    redraw()
                }
            }
            type("abc")
            assertEquals("target", node.name)
            assertEquals(before, prefabDocument.history.position)
            panel.runtime.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0)
            panel.runtime.unfocus()
            assertEquals("target", node.name)
            type("123")
            panel.runtime.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0)
            assertEquals("target123", node.name)
            assertEquals(before + 1, prefabDocument.history.position)
            type("я")
            panel.runtime.unfocus()
            assertEquals("target123я", node.name)
            assertEquals(node.address, selectedAddress)
            assertTrue(prefabDocument.history.undo())
            assertEquals("target123", node.name)
        }
    }

    @Test
    fun `a delayed render cleanup cannot close the next preview of the same tab`() = editor {
        frame()
        ui.switch(SurfaceMode.UI)
        frame()
        val previous = assertNotNull(preview.previewRoot)
        ui.close()
        animations.close()
        val release = preview.detach()
        assertNull(preview.previewRoot)
        frame()
        val active = assertNotNull(preview.previewRoot)
        assertNotSame(previous, active)
        val surface = assertNotNull(active.componentOfType<UiSurface>())
        release.close()
        assertTrue(previous.scene.isClosed)
        assertSame(active, preview.previewRoot)
        assertEquals(SurfaceResolution(320, 180), surface.resolution)
        frame()
        assertNotNull(ui.current?.layouts?.get(root.child("label")!!.address))
    }

    @Test
    fun `a cutscene fits the current canvas around its center and keeps the requested aspect across dock changes`() = editor {
        val content = EmbeddedSceneDocument.Content(prefabDocument.prefab, AnimationAsset(), Unit)
        val document = object : EmbeddedSceneDocument<Unit>(content, "intro", prefabDocument.encode()) {
            override fun readContent(bytes: ByteArray) = content
            override fun writeContent(content: Content<Unit>) = content.scene.bytes()
        }
        document.use {
            animations.bindPrimary(it)
            ui.viewport = UiRect(0f, 0f, 854f, 492f)
            ui.viewportSize = true
            frame()
            ui.switch(SurfaceMode.UI)
            fun resize(width: Float, height: Float): SurfaceView {
                ui.bounds = UiRect(246f, 30f, width, height)
                ui.update(time)
                time += 16_000_000L
                val view = assertNotNull(ui.current).view
                assertEquals(width / 2f, view.rect.x + view.rect.width / 2f, 0.001f)
                assertEquals(height / 2f, view.rect.y + view.rect.height / 2f, 0.001f)
                assertEquals(1f, view.scale, 0.005f)
                return view
            }
            assertEquals(SurfaceResolution(262, 151), resize(262f, 438f).size)
            assertEquals(SurfaceResolution(584, 336), resize(584f, 438f).size)
            ui.manual = SurfaceResolution(16, 9)
            assertEquals(SurfaceResolution(640, 360), resize(800f, 360f).size)
            assertEquals(SurfaceResolution(320, 180), resize(320f, 360f).size)
            assertEquals(SurfaceResolution(320, 180), root.config<UiSurface>()!![UiSurface::resolution])
        }
    }

    @Test
    fun `a rejected widget drop preserves its instance and obsolete inspector callbacks cannot edit a replacement`() = editor {
        assertTrue(insertWidget(this, root, "view", ComponentConfig.of<UiSceneView>(), ""))
        assertTrue(insertWidget(this, root, "box", ComponentConfig.of<UiBox>(), ""))
        val box = root.child("box")!!
        val size = box.config<UiSize>()!!
        val id = box.configEntry<UiSize>()!!.key
        val before = prefabDocument.encode()
        assertFalse(vfxDocument.moveNode(box.address, root.child("view")!!.address))
        assertSame(box, root.child("box"))
        assertContentEquals(before, prefabDocument.encode())
        prefabDocument.rebuildFromPrefab(prefabDocument.prefab)
        assertTrue(box.isRemoved)
        ui.edits.change(box, id, size)
        assertContentEquals(before, prefabDocument.encode())
    }

    @Test
    fun `drag moves the selected box but a click selects its full size scene view`() = editor {
        assertTrue(insertWidget(this, root, "box", ComponentConfig.of<UiBox>(), ""))
        assertTrue(insertWidget(this, root.child("box")!!, "view", ComponentConfig.of<UiSceneView>(), ""))
        val box = root.child("box")!!
        val child = box.child("view")!!
        selectNode(box.address)
        ui.snapping = false
        frame()
        val image = assertNotNull(ui.current)
        val press = UiEvent(UiEventKind.PRESS, image.frame.root, localX = 320f, localY = 180f)
        assertEquals(child.address, image.pick(image.view.local(320f, 180f)))
        ui.press(press)
        ui.drag(press.copy(dragTotalX = 30f))
        ui.release(press)
        assertEquals(box.address, selectedAddress)
        assertEquals(15f, box.localTransform.translation.x)
        assertEquals(0f, child.localTransform.translation.x)
        frame()
        ui.press(press)
        ui.release(press)
        assertEquals(child.address, selectedAddress)
    }

    @Test
    fun `a sampler can read other UI surfaces but not plain nodes or its own canvas`() = editor {
        val widget = root.child("label")!!
        assertTrue(widget.samplerSources(root).isEmpty())
        val other = root.scene.create("other").apply { attach(UiSurface()) }
        assertEquals(listOf(widget.textureSource(other.componentOfType<UiSurface>()!!)), widget.samplerSources(other))
    }

    @Test
    fun `resetting an effect preserves the selected material`() {
        val effect = UiFilterEffect.Shader("test:custom.post", arguments = mapOf("Value" to 0.1f))
        assertEquals(UiFilterEffect.Shader(effect.name), effect.resetParameters())
    }

    @Test
    fun `shader time advances at frame resolution after long uptime and follows a paused timeline`(@TempDir dir: Path) = editor {
        time = 2_500_000_000_000_000L
        frame()
        ui.switch(SurfaceMode.UI)
        frame()
        val start = assertNotNull(ui.current).frame.materialTime
        for (i in 1..60) {
            val now = time + (i - 1) * 16_666_667L
            ui.update(now)
            val snapshot = assertNotNull(ui.current).frame
            assertEquals(now / 1_000_000L, snapshot.nowMillis)
            assertEquals(start + 0.016f + (i - 1) / 60f, snapshot.materialTime, 0.000001f)
        }

        time += 1_000_000_000L
        val path = dir.resolve("clock.anim")
        Files.write(path, AnimationFormat.write(AnimationAsset(duration = 2f)))
        animations.select(SceneAnimOption("clock", path.toString(), "test:clock.anim", true))
        val timeline = assertNotNull(animations.session).timeline
        for (at in listOf(1.5f, 1.5f, 0.25f, 0f)) {
            timeline.applyCurrentTime(at)
            frame()
            assertEquals(at, assertNotNull(ui.current).frame.materialTime)
        }
    }

    private fun SceneEditorState.frame() {
        preview.sync(vfxDocument, "")
        ui.bounds = UiRect(0f, 0f, 640f, 360f)
        ui.update(time)
        time += 16_000_000L
    }

    @Test
    fun `canvas skips transparent branches and picks them again after a fade starts`() = editor {
        assertTrue(insertWidget(this, root, "bottom", ComponentConfig.of<UiBox>(), ""))
        assertTrue(insertWidget(this, root, "top", ComponentConfig.of<UiBox>(), ""))
        val top = root.child("top")!!
        assertTrue(insertWidget(this, top, "inner", ComponentConfig.of<UiBox>(), ""))
        val inner = top.child("inner")!!
        val bottom = root.child("bottom")!!
        frame()
        ui.switch(SurfaceMode.UI)
        frame()
        val point = UiVec3(136f, 85f)
        assertEquals(inner.address, ui.current!!.pick(point))
        val opacity = ComponentConfig.of<UiOpacity>()
        val id = UUID.randomUUID()
        ui.edits.write(top, id, SceneStyleModifiers.write(opacity, UiProps.Opacity, 0f))
        frame()
        assertEquals(bottom.address, ui.current!!.pick(point))
        assertEquals(bottom.address, ui.current!!.pick(point, bottom.address))
        ui.edits.change(top, id, SceneStyleModifiers.write(opacity, UiProps.Opacity, 0.1f))
        frame()
        assertEquals(inner.address, ui.current!!.pick(point))
    }

    @Test
    fun `clicks cycle through a stack while dragging keeps the chosen layer`() = editor {
        assertTrue(insertWidget(this, root, "bottom", ComponentConfig.of<UiBox>(), ""))
        assertTrue(insertWidget(this, root, "top", ComponentConfig.of<UiBox>(), ""))
        frame()
        ui.switch(SurfaceMode.UI)
        ui.snapping = false
        clearSelection()
        frame()
        val image = assertNotNull(ui.current)
        val top = root.child("top")!!
        val bottom = root.child("bottom")!!
        val point = image.view.canvas(UiVec3(136f, 85f))
        val click = UiEvent(UiEventKind.PRESS, image.frame.root, localX = point.x, localY = point.y)
        for (node in listOf(top, bottom, top, bottom)) {
            ui.press(click)
            ui.release(click)
            assertEquals(node.address, selectedAddress)
            frame()
        }
        ui.press(click)
        ui.drag(click.copy(dragTotalX = 12f))
        ui.release(click)
        assertEquals(bottom.address, selectedAddress)
        assertEquals(6f, bottom.localTransform.translation.x, 0.001f)
        assertEquals(0f, top.localTransform.translation.x, 0.001f)
    }

    @Test
    fun `decorations are selectable and canvas movement commits or cancels one gesture`() = editor {
        frame()
        ui.switch(SurfaceMode.UI)
        frame()
        val image = assertNotNull(ui.current)
        val label = root.child("label")!!
        assertEquals(label.address, image.pick(UiVec3(10f, 10f)))
        val press = UiEvent(UiEventKind.PRESS, image.frame.root, localX = 20f, localY = 20f)
        ui.snapping = false
        ui.press(press)
        ui.drag(press.copy(dragTotalX = 16f))
        ui.drag(press.copy(dragTotalX = 36f))
        assertEquals(18f, label.localTransform.translation.x)
        assertTrue(ui.cancel())
        assertEquals(0f, label.localTransform.translation.x)
        ui.press(press)
        ui.drag(press.copy(dragTotalX = 42f))
        ui.release(press.copy(localX = 1000f))
        assertEquals(21f, label.localTransform.translation.x)
        assertTrue(prefabDocument.history.undo())
        assertEquals(0f, label.localTransform.translation.x)
    }

    @Test
    fun `anchor compensation and target change share undo`() = editor {
        frame()
        ui.switch(SurfaceMode.UI)
        frame()
        val label = root.child("label")!!
        selectNode(label.address)
        ui.keep = true
        ui.edits.retarget(root)
        frame()
        assertNull(label.config<UiAnchor>()!!.refAddress("target"))
        val item = ui.current!!.layouts.getValue(label.address)
        assertEquals(0f, item.inputTransform.project(0f, 0f)!!.x, 0.001f)
        assertTrue(prefabDocument.history.undo())
        assertSame(root.child("target"), label.config<UiAnchor>()!!.refAddress("target")?.let(label::resolveAddress))
        assertEquals(0f, label.localTransform.translation.x)
    }

    @Test
    fun `renaming updates anchors and open animation including undo`(@TempDir dir: Path) = editor {
        val path = dir.resolve("scene.anim")
        val track = NodeAnimationTrack("target", NodeTrackProperty.POSITION, target = SceneAddress.self("target"))
        Files.write(path, AnimationFormat.write(AnimationAsset(nodes = listOf(track))))
        animations.select(SceneAnimOption("scene", path.toString(), "test:scene.anim", true))
        val target = root.child("target")!!
        val original = target.address
        assertTrue(relocate(target, root.address.child("other")) { vfxDocument.renameNode(original, "other") })
        fun check(name: String) {
            assertSame(root.child(name), root.child("label")!!.run { config<UiAnchor>()!!.refAddress("target")?.let(::resolveAddress) })
            assertEquals(SceneAddress.self(name), animations.document!!.animation.nodes.single().target)
        }
        check("other")
        assertTrue(prefabDocument.history.undo())
        check("target")
        assertTrue(prefabDocument.history.redo())
        check("other")
    }

    @Test
    fun `filter order does not change parameter identity and incompatible vector tracks are rejected`() = editor {
        val node = root.child("label")!!
        val id = node.configEntry<UiFilter>()!!.key
        shiftFilter(node, id, 1)
        assertEquals(1, (node.component(id) as ComponentConfig)[UiFilter::order])
        assertTrue(prefabDocument.history.undo())
        assertEquals(0, (node.component(id) as ComponentConfig)[UiFilter::order])
        val effect = UiFilterEffect.Shader("test", mapOf("amount" to 0.2f), mapOf("tint" to listOf(1f, 0f, 0f)))
        val filter = UiFilter(effect)
        val field = ComponentFields.animatable(filter).first { it.name.endsWith("tint#3.1") }
        val track = PropertyAnimationTrack(componentId = id, property = field.name,
            curves = listOf(TrackCurve(channel = 0, keys = listOf(CurveKey(value = 0.75f)))))
        val sampled = ComponentFields.driveAll(filter, listOf(track), 0f, 1f) as UiFilter
        assertEquals(0.75f, ComponentFields.read(sampled, field.name)!!.single())
        assertEquals(0f, ComponentFields.read(filter, field.name)!!.single())
        assertEquals(listOf(field.name), ComponentFields.changed(filter, sampled))
        val changed = UiFilter(effect.copy(vectors = mapOf("tint" to listOf(0f, 1f))))
        assertNull(ComponentFields.read(changed, field.name))
    }

    @Test
    fun `recording pose and width follows seek without baking preview into the prefab`(@TempDir dir: Path) = editor {
        frame()
        ui.switch(SurfaceMode.UI)
        frame()
        val path = dir.resolve("gesture.anim")
        Files.write(path, AnimationFormat.write(AnimationAsset(duration = 2f)))
        val option = SceneAnimOption("gesture", path.toString(), "test:gesture.anim", true)
        animations.select(option)
        val session = animations.session!!
        session.timeline.isRecording = true
        val node = root.child("label")!!
        val size = node.config<UiSize>()!!
        val sizeId = node.configEntry<UiSize>()!!.key
        val before = prefabDocument.encode()
        selectComponent(node.address, sizeId)
        fun record(time: Float, x: Float, width: Float) {
            session.timeline.applyCurrentTime(time)
            animations.stepPreview(0f)
            SurfacePose(this, node).move(x - session.bonePose(session.addressFor(listOf("label"))).position.x, 0f)
            ui.edits.change(node, sizeId, SceneStyleModifiers.write(size, UiProps.Width, width.px))
        }
        record(0f, 20f, 140f)
        record(1f, 0f, 100f)
        assertTrue(animations.document!!.animation.properties.any { it.componentId == sizeId })
        animations.saveIfModified()
        animations.select(option)
        val reopened = animations.session!!
        fun verify(at: Float, x: Float, width: Float) {
            reopened.timeline.applyCurrentTime(at)
            animations.stepPreview(0f)
            frame()
            val item = ui.current!!.layouts.getValue(node.address)
            assertEquals(width, item.rect.width, 0.001f)
            assertEquals(x, preview.node(node.address)!!.localTransform.translation.x, 0.001f)
        }
        verify(1f, 0f, 100f)
        verify(0f, 20f, 140f)
        ui.switch(SurfaceMode.RESULT)
        verify(1f, 0f, 100f)
        assertEquals(sizeId, selectedComponent)
        assertContentEquals(before, prefabDocument.encode())
    }

    @Test
    fun `result routes focus to the preview and discards local actions on exit`() = editor {
        frame()
        ui.switch(SurfaceMode.RESULT)
        frame()
        val label = root.child("label")!!
        HollowUiSurface().use { outer ->
            outer.setContent { SceneUiCanvas(this@editor) }
            outer.frame(640f, 360f, 10f, 10f, time)
            outer.runtime.mouseClicked(500f, 100f, 0)
            outer.runtime.mouseReleased(500f, 100f, 0)
            assertTrue(outer.runtime.keyPressed(GLFW.GLFW_KEY_TAB, 0, 0))
            assertTrue(outer.runtime.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0))
            frame()
            assertFalse(preview.node(label.address)!!.enabled)
            assertTrue(label.enabled)
            ui.switch(SurfaceMode.UI)
            frame()
            assertTrue(preview.node(label.address)!!.enabled)
            assertNotNull(ui.current!!.layouts[label.address])
        }
    }

    @Test
    fun `resize preserves percentages and leaves automatic dimensions untouched`() = editor {
        val label = root.child("label")!!
        val size = label.config<UiSize>()!!
        ui.edits.change(label, label.configEntry<UiSize>()!!.key, SceneStyleModifiers.write(
            SceneStyleModifiers.write(size, UiProps.Width, 50.percent), UiProps.Height, UiLength.Auto))
        frame()
        ui.switch(SurfaceMode.UI)
        frame()
        ui.snapping = false
        val gesture = ui.edits.begin(ui.current!!, label.address, UiVec3(10f, 10f), SurfaceHandle.RESIZE)!!
        gesture.drag(64f, 12f)
        val resized = label.config<UiSize>()!!
        assertEquals(60.percent, SceneStyleModifiers.read(resized, UiProps.Width))
        assertEquals(UiLength.Auto, SceneStyleModifiers.read(resized, UiProps.Height))
    }

    @Test
    fun `resizing a percentage uses the parent space left after margins`() = editor {
        val label = root.child("target")!!
        val size = label.config<UiSize>()!!
        ui.edits.change(label, label.configEntry<UiSize>()!!.key, SceneStyleModifiers.write(size, UiProps.Width, 50.percent))
        ui.edits.write(label, UUID.randomUUID(), SceneStyleModifiers.write(ComponentConfig.of<UiMargin>(),
            UiProps.Margin, UiInsets.all(10.percent)))
        frame()
        ui.switch(SurfaceMode.UI)
        frame()
        ui.snapping = false
        val image = assertNotNull(ui.current)
        val before = image.layouts.getValue(label.address).rect.width
        assertEquals(128f, before, 0.001f)
        val gesture = ui.edits.begin(image, label.address, UiVec3(10f, 10f), SurfaceHandle.WIDTH)!!
        gesture.drag(64f, 0f)
        frame()
        assertEquals(before + 32f, ui.current!!.layouts.getValue(label.address).rect.width, 0.001f)
        assertEquals(62.5.percent, SceneStyleModifiers.read(label.config<UiSize>()!!, UiProps.Width))
    }

    @Test
    fun `standalone widget uses a preview carrier without changing saved hierarchy`() {
        val bytes = Scene(SceneContext.SERVER_DATA).use { scene ->
            val carrier = scene.create("surface").apply { attach(UiSurface()) }
            ScenePrefab.capture(carrier.control("widget")).bytes()
        }
        HollowIdePrefabDocument(bytes).use { document ->
            val state = SceneEditorState(document, HollowIdeVfxDocument(document), false)
            try {
                state.frame()
                state.ui.switch(SurfaceMode.UI)
                state.frame()
                val image = assertNotNull(state.ui.current)
                assertEquals(document.root.address, image.pick(UiVec3(10f, 10f)))
                assertNotNull(state.preview.previewRoot!!.parent?.componentOfType<UiSurface>())
                assertContentEquals(bytes, document.encode())
            } finally {
                state.ui.close()
                state.preview.close()
            }
        }
    }

    @Test
    fun `reparenting a target rewrites the saved reference and preserves external tracks`() = editor {
        val box = Scene(SceneContext.SERVER_DATA).use { scene ->
            val surface = scene.create("surface").apply { attach(UiSurface()) }
            ScenePrefab.capture(surface.create("box").apply { attach(UiBox()) })
        }
        assertTrue(prefabDocument.edit(box.insertion(root, "box")))
        val target = root.child("target")!!
        val parent = root.child("box")!!
        val address = parent.address.child("target")
        assertTrue(relocate(target, address) {
            prefabDocument.edit(SceneEdit.Move(target.address, root.address, parent.address))
        })
        HollowIdePrefabDocument(prefabDocument.encode()).use { reopened ->
            val label = reopened.root.child("label")!!
            assertEquals(address, label.config<UiAnchor>()!!.refAddress("target")?.let(label::resolveAddress)?.address)
        }
        val external = SceneAddress.external(target.configEntry<UiSize>()!!.key, "target")
        val track = PropertyAnimationTrack(target = external, property = "opacity")
        val animation = AnimationAsset(properties = listOf(track))
        assertEquals(animation, animation.relocated(listOf("target"), listOf("box", "target")))
        assertTrue(prefabDocument.history.undo())
        assertSame(root.child("target"), root.child("label")!!.run { config<UiAnchor>()!!.refAddress("target")?.let(::resolveAddress) })
    }

    @Test
    fun `resizing a centered widget creates its size atomically and leaves scale alone`() = editor {
        assertTrue(insertWidget(this, root, "new", ComponentConfig.of<UiButton>(), "Run"))
        val node = root.child("new")!!
        frame()
        ui.switch(SurfaceMode.UI)
        ui.snapping = false
        frame()
        val image = ui.current!!
        val initial = image.layouts.getValue(node.address).shownRect()
        val handle = ui.edits.handles(image).first { it.kind == SurfaceHandle.RESIZE }
        val press = image.view.canvas(handle.point)
        val event = UiEvent(UiEventKind.PRESS, image.frame.root, localX = press.x, localY = press.y)
        ui.press(event)
        ui.drag(event.copy(dragTotalX = 12f, dragTotalY = 8f))
        ui.drag(event.copy(dragTotalX = 44f, dragTotalY = 28f))
        ui.release(event)
        frame()
        val result = ui.current!!.layouts.getValue(node.address).shownRect()
        assertEquals(initial.x, result.x, 0.01f)
        assertEquals(initial.y, result.y, 0.01f)
        assertEquals(initial.width + 22f, result.width, 0.01f)
        assertEquals(initial.height + 14f, result.height, 0.01f)
        assertEquals(Vec3f.ONES, node.localTransform.scale)
        assertTrue(prefabDocument.history.undo())
        assertNull(node.config<UiSize>())
        assertEquals(Vec3f.ZERO, node.localTransform.translation)
    }

    @Test
    fun `a selected widget can be dragged back from outside the logical screen`() = editor {
        val label = root.child("label")!!
        selectNode(label.address)
        SurfacePose(this, label).move(350f, 20f)
        frame()
        ui.switch(SurfaceMode.UI)
        ui.zoom = 0.5f
        ui.snapping = false
        frame()
        val image = ui.current!!
        val point = UiVec3(365f, 30f)
        assertNull(image.pick(point))
        assertEquals(label.address, ui.pick(image, point))
        val cursor = image.view.canvas(point)
        val press = UiEvent(UiEventKind.PRESS, image.frame.root, localX = cursor.x, localY = cursor.y)
        ui.press(press)
        ui.drag(press.copy(dragTotalX = -200f))
        ui.release(press)
        assertEquals(150f, label.localTransform.translation.x)
    }

    @Test
    fun `model drops use scene views and never mount on a button`() = editor {
        val button = root.child("label")!!
        val asset = HollowIdeFileDrag("assets/test/models/robot.gltf")
        assertFalse(canDropSceneAsset(button, asset))
        assertFailsWith<IllegalArgumentException> { button.setSceneSource(SceneSource("test:models/robot.gltf")) }
        assertNull(button.sceneSource)
        assertTrue(canDropSceneAsset(root, asset))
        assertTrue(dropUiAsset(this, root, asset))
        val view = root.child("robot")!!
        assertEquals("test:models/robot.gltf", view.children.single().sceneSource?.location)
        preview.sync(vfxDocument, assetPath)
        val camera = preview.node(view.address)!!.componentOfType<UiSceneView>()!!.viewMatrix()
        val center = camera.transformPosition(Vector3f(0f, 1f, 0f))
        assertEquals(0f, center.x, 0.0001f)
        assertEquals(0f, center.y, 0.0001f)
        assertTrue(center.z < -2f)
        assertNull(view.sceneSource)
        selectNode(view.children.single().address)
        assertEquals(SurfaceMode.VIEW, ui.mode)
        assertEquals(view.address, ui.viewAddress)
        selectNode(view.address)
        assertEquals(SurfaceMode.UI, ui.mode)
        assertNull(ui.viewAddress)
        assertTrue(prefabDocument.history.undo())
        assertNull(root.child("robot"))
    }

    @Test
    fun `widget menus group by descriptor metadata and preserve the selected component`() {
        val choices = listOf(UiBox::class, UiButton::class, UiText::class, UiSceneView::class)
            .map { requireNotNull(ComponentRegistry.ofOrNull(it)) }
        val picked = mutableListOf<Any>()
        val menu = componentTypeItems(choices) { picked += it }
        assertEquals(3, menu.size)
        val items = menu.flatMap { it.children.orEmpty() }
        assertEquals(choices.size, items.size)
        assertTrue(items.all { it.mark != null })
        items.forEach { it.onClick() }
        assertEquals(choices.toSet(), picked.toSet())
        for (type in choices) {
            assertNotNull(ComponentLabels.category(type.codec.descriptor))
            assertEquals(ComponentLabels.componentIcon(type.codec.descriptor), ComponentLabels.componentIcon(type.syncCodec.descriptor))
        }
    }

    @Test
    fun `preview raster window matches input coordinates at fractional zoom and pan`() {
        val view = SurfaceView(SurfaceResolution(870, 492), 3.03f, -1060.75f, -512.5f)
        val panel = UiRect(0f, 0f, 372f, 404f)
        val rect = view.visibleWindow(panel)
        assertEquals(view.local(0f, 0f).x, rect.x)
        assertEquals(view.local(0f, 0f).y, rect.y)
        val corner = view.canvas(UiVec3(rect.x + rect.width, rect.y + rect.height))
        assertEquals(panel.width, corner.x, 0.001f)
        assertEquals(panel.height, corner.y, 0.001f)
    }

    @Test
    fun `filter kind and parameters survive editing and undo`() = editor {
        val label = root.child("label")!!
        val initial = label.config<UiFilter>()!!
        val id = label.configEntry<UiFilter>()!!.key
        val blur = UiFilterEffect.Blur(7f)
        ui.edits.change(label, id, initial.with(UiFilter::effect, blur))
        assertEquals(blur, (label.component(id) as ComponentConfig)[UiFilter::effect])
        HollowIdePrefabDocument(prefabDocument.prefab.bytes()).use { restored ->
            assertEquals(blur, (restored.root.child("label")!!.component(id) as ComponentConfig)[UiFilter::effect])
        }
        assertTrue(prefabDocument.history.undo())
        assertIs<UiFilterEffect.Grayscale>((label.component(id) as ComponentConfig)[UiFilter::effect])
    }

    @Test
    fun `a continuous camera edit can be undone in one step`() = editor {
        assertTrue(insertWidget(this, root, "view", ComponentConfig.of<UiSceneView>(), "View"))
        val node = root.child("view")!!
        val id = node.configEntry<UiSceneView>()!!.key
        preview.sync(vfxDocument, assetPath)
        fun rotation() = preview.node(node.address)!!.componentOfType<UiSceneView>()!!.cameraRotation
        val initialRotation = rotation()
        val position = prefabDocument.history.position
        for (angle in 1..30) {
            val view = assertIs<ComponentConfig>(node.component(id))
            ui.edits.change(node, id, view.with(UiSceneView::cameraRotation, Vec3f(0f, angle.toFloat(), 0f)))
        }
        preview.sync(vfxDocument, assetPath)
        assertEquals(30f, rotation().y)
        assertEquals(position + 1, prefabDocument.history.position)
        assertTrue(prefabDocument.history.undo())
        preview.sync(vfxDocument, assetPath)
        assertEquals(initialRotation, rotation())
    }

    @Test
    fun `dragging the top left corner proportionally pins the bottom right`() = editor {
        assertTrue(insertWidget(this, root, "photo", ComponentConfig.of<UiImage>(), "Photo"))
        val node = root.child("photo")!!
        frame()
        ui.switch(SurfaceMode.UI)
        frame()
        val image = ui.current!!
        val before = image.layouts.getValue(node.address).shownRect()
        val handles = ui.edits.handles(image).filter { it.kind.resize }
        assertEquals(8, handles.size)
        val grip = handles.single { it.kind == SurfaceHandle.TOP_LEFT }
        val gesture = ui.edits.begin(image, node.address, grip.point, grip.kind)!!
        gesture.drag(-20f, -4f, uniform = true, bypassSnap = true)
        frame()
        val after = ui.current!!.layouts.getValue(node.address).shownRect()
        assertEquals(before.width + 10f, after.width, 0.01f)
        assertEquals(after.width, after.height, 0.01f)
        assertEquals(before.x + before.width, after.x + after.width, 0.01f)
        assertEquals(before.y + before.height, after.y + after.height, 0.01f)
    }

    @Test
    fun `edge snapping creates responsive dimensions and Alt keeps pixels`() = editor {
        val node = root.child("target")!!
        frame()
        ui.switch(SurfaceMode.UI)
        frame()
        val grab = ui.edits.begin(ui.current!!, node.address, UiVec3(100f, 16f), SurfaceHandle.WIDTH)!!
        grab.drag(438f, 0f, bypassSnap = true)
        fun size() = node.config<UiSize>()!!
        assertEquals(319.px, SceneStyleModifiers.read(size(), UiProps.Width))
        grab.drag(438f, 0f)
        assertEquals(UiLength.Fill, SceneStyleModifiers.read(size(), UiProps.Width))
        assertEquals(UiLength.Percent(32f / 180f), SceneStyleModifiers.read(size(), UiProps.Height))
        ui.manual = SurfaceResolution(640, 360)
        frame()
        val fixed = ui.current!!.layouts.getValue(node.address)
        assertEquals(320f, fixed.rect.width)
        assertEquals(640f, fixed.shownRect().width)
        val surface = root.config<UiSurface>()!!
        ui.edits.change(root, root.configEntry<UiSurface>()!!.key, surface.with(UiSurface::resolution, null))
        frame()
        val adaptive = ui.current!!.layouts.getValue(node.address)
        assertEquals(640f, adaptive.rect.width)
        assertEquals(64f, adaptive.rect.height, 0.01f)
    }
}
