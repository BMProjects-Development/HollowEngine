package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.editor.CustomGizmoFrame
import ru.hollowhorizon.hollowengine.client.ui.HollowUiSurface
import ru.hollowhorizon.hollowengine.client.ui.UiLength
import ru.hollowhorizon.hollowengine.client.ui.UiVec3
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeVfxDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.bytes
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.layout.shownRect
import ru.hollowhorizon.hollowengine.client.ui.style.UiProps
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.scene.*
import kotlin.test.*

class SceneCanvasToolsTest : SceneEditorFixture() {
    @Test
    fun `a pending gizmo frame drops a deleted selection even before the preview syncs`() = editor {
        val label = root.child("label")!!
        prefabDocument.addNode(root, "sibling")
        val order = root.children.map { it.name }
        val address = label.address
        selectNode(address)
        preview.sync(vfxDocument, assetPath)
        preview.showShape = true
        val host = assertNotNull(gizmoHost(address))
        val displayed = assertNotNull(host.selectedNode)
        val id = label.configEntry<UiButton>()!!.key
        val original = assertIs<ComponentConfig>(label.component(id))
        assertTrue(removeNode(this, label))
        assertFalse(displayed.isRemoved)
        assertSame(CustomGizmoFrame.EMPTY, gizmo.customFrame(host))
        assertNull(host.selectedNode)
        assertTrue(prefabDocument.history.undo())
        assertEquals(order, root.children.map { it.name })
        val restored = assertNotNull(vfxDocument.node(address))
        assertNotSame(label, restored)
        host.editComponent(displayed, id, original.with(UiButton::label, "stale"))
        assertEquals(original[UiButton::label], restored.config<UiButton>()!![UiButton::label])
        preview.sync(vfxDocument, assetPath)
        val current = assertNotNull(gizmoHost(address))
        assertNotNull(current.selectedNode)
        assertTrue(prefabDocument.history.redo())
        assertNull(current.selectedNode)
    }

    @Test
    fun `removing a prefab source or its parent invalidates gizmos on imported descendants`() {
        val assets = TestPrefabSource("test_gizmo")
        val id = "${assets.namespace}:actor".rl
        assets.files[id] = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "hand")))
        ScenePrefabs.register(assets)
        try {
            HollowIdePrefabDocument(ScenePrefab.empty().bytes()).use { document ->
                val state = SceneEditorState(document, HollowIdeVfxDocument(document), false)
                try {
                    val actor = document.addNode(state.root, "actor")
                    val mount = SceneEdit.Source(actor.address, null, SceneSource(id.toString()))
                    assertTrue(document.edit(mount))
                    val hand = assertNotNull(actor.child("hand"))
                    val address = hand.address
                    assertTrue(document.setPose(hand, TrsTransformF().apply { translate(2f, 0f, 0f) }))
                    state.selectNode(address)
                    state.preview.sync(state.vfxDocument, "")
                    val first = assertNotNull(state.gizmoHost(address))
                    assertNotNull(first.selectedNode)
                    assertTrue(document.edit(mount.inverse()))
                    assertNull(first.selectedNode)
                    assertTrue(document.history.undo())
                    assertEquals(2f, assertNotNull(actor.child("hand")).localTransform.translation.x)
                    state.preview.sync(state.vfxDocument, "")
                    val second = assertNotNull(state.gizmoHost(address))
                    assertNotNull(second.selectedNode)
                    assertTrue(removeNode(state, actor))
                    assertNull(second.selectedNode)
                    state.preview.sync(state.vfxDocument, "")
                    assertNull(state.gizmoTarget(address))
                } finally {
                    state.ui.close()
                    state.animations.close()
                    state.preview.close()
                }
            }
        } finally {
            ScenePrefabs.unregister(assets.namespace)
        }
    }

    @Test
    fun `editing a widget field copies the authored reference and leaves the bound action untouched`() = editor {
        val target = assertNotNull(root.child("target"))
        val action = assertNotNull(target.config<UiAction>())
        val changed = action.with(UiAction::action, SurfaceAction.EVENT)
        assertEquals(SurfaceAction.EVENT, changed[UiAction::action])
        assertEquals(SurfaceAction.TOGGLE, action[UiAction::action])
        assertEquals(assertNotNull(action.refAddress("target")), changed.refAddress("target"))
        assertSame(root.child("label"), target.resolveAddress(assertNotNull(action.refAddress("target"))))
        val id = assertNotNull(root.configEntry<UiSurface>()).key
        val surface = assertNotNull(root.config<UiSurface>())
        HollowUiSurface().use { view ->
            view.setContent { SceneComponentFields(this@editor, root, id, surface) }
            val frame = view.frame(640f, 1600f, -1f, -1f, time)
            assertNotNull(frame.nodeByIdentifier("insp-enum/${id}/fit"))
            assertNull(frame.nodeByIdentifier("insp-optional/${id}/refreshRate"))
        }
    }

    @Test
    fun `component handles read the simulation and only commit the edited field`() = editor {
        preview.sync(vfxDocument, assetPath)
        val node = assertNotNull(root.child("label"))
        val id = assertNotNull(node.configEntry<UiButton>()).key
        val host = assertNotNull(gizmoHost(node.address))
        val displayed = assertNotNull(host.selectedNode)
        assertSame(preview.node(node.address), displayed)
        assertSame(preview.previewRoot, host.root)
        val live = assertIs<UiButton>(displayed.component(id))
        val original = assertIs<ComponentConfig>(node.component(id))
        live.label = "Sampled"
        val newValue = !live.translate
        host.beginEdit()
        host.editComponent(displayed, id, live.edited { translate = newValue })
        host.endEdit()
        val saved = assertIs<ComponentConfig>(node.component(id))
        assertEquals(original[UiButton::label], saved[UiButton::label])
        assertEquals(newValue, saved[UiButton::translate])
        assertTrue(prefabDocument.history.undo())
        assertEquals(original.encode(true), node.editComponentData(id, false))
    }

    @Test
    fun `branch shortcuts use snapshots, respect selection and undo cut and paste separately`() = editor {
        val ctrl = GLFW.GLFW_MOD_CONTROL
        fun command(key: Int) = branchShortcut(key, ctrl, false)
        val label = assertNotNull(root.child("label"))
        val target = assertNotNull(root.child("target"))
        ui.switch(SurfaceMode.UI)
        selectNode(label.address)
        assertTrue(command(GLFW.GLFW_KEY_C))
        assertTrue(command(GLFW.GLFW_KEY_V))
        val copy = assertNotNull(selectedAddress?.let(vfxDocument::node))
        assertNotSame(label, copy)
        assertSame(target, copy.config<UiAnchor>()?.refAddress("target")?.let(copy::resolveAddress))
        assertTrue(label.components.keys.intersect(copy.components.keys).isEmpty())
        assertTrue(command(GLFW.GLFW_KEY_X))
        assertTrue(copy.isRemoved)
        assertTrue(command(GLFW.GLFW_KEY_V))
        assertEquals(3, root.children.size)
        assertTrue(prefabDocument.history.undo())
        assertEquals(2, root.children.size)
        assertTrue(prefabDocument.history.undo())
        assertEquals(3, root.children.size)
        selectNode(label.address)
        assertTrue(command(GLFW.GLFW_KEY_D))
        assertEquals(4, root.children.size)
        ui.switch(SurfaceMode.RESULT)
        assertFalse(command(GLFW.GLFW_KEY_X))
        assertEquals(4, root.children.size)
    }

    @Test
    fun `symmetric resize uses the content area and respects the bypass key at double zoom`() = editor {
        val target = assertNotNull(root.child("target"))
        assertTrue(prefabDocument.setPose(target, TrsTransformF().apply { translate(10f, 0f, 0f) }))
        preview.sync(vfxDocument, "")
        ui.bounds = UiRect(0f, 0f, 640f, 360f)
        ui.update(time)
        ui.switch(SurfaceMode.UI)
        ui.update(time + 16000000L)
        assertEquals(10f, ui.current!!.layouts.getValue(target.address).shownRect().x, 0.001f)
        val grab = assertNotNull(ui.edits.begin(ui.current!!, target.address, UiVec3(110f, 16f), SurfaceHandle.WIDTH))
        fun width() = assertIs<UiLength.Px>(SceneStyleModifiers.read(target.config<UiSize>()!!, UiProps.Width)).value
        grab.drag(398f, 0f)
        assertEquals(300f, width(), 0.001f)
        assertEquals(listOf(GuideSpan(0f, 10f), GuideSpan(310f, 320f)), grab.guideX?.gaps)
        grab.drag(398f, 0f, bypassSnap = true)
        assertEquals(299f, width(), 0.001f)
        assertNull(grab.guideX)
    }

    @Test
    fun `equal gaps work in both directions, on resize and between neighbors of different widths`() {
        val parent = UiRect(0f, 0f, 500f, 180f)
        fun box(x: Float, w: Float) = UiRect(x, 20f, w, 20f)
        fun snap(x: Float, others: List<UiRect>, delta: Float, edge: Int = 0) =
            SurfaceSnapAxis(parent, box(x, 30f), others, true).snap(delta, 0f, edge, 0, 5f)
        val left = box(10f, 20f)
        val middle = box(40f, 40f)
        val right = box(90f, 20f)
        val after = snap(100f, listOf(left, middle, box(82f, 5f).copy(y = 100f)), -8f)
        assertEquals(-10f, after.delta)
        assertEquals(listOf(GuideSpan(30f, 40f), GuideSpan(80f, 90f)), after.gaps)
        assertEquals(-10f, snap(10f, listOf(middle, right), -9f).delta)
        assertEquals(5f, snap(40f, listOf(left, right), 7f).delta)
        assertEquals(10f, snap(40f, listOf(left, right), 8f, 1).delta)
        assertTrue(snap(100f, listOf(left, middle), 9f).gaps.isEmpty())
        val vertical = SurfaceSnapAxis(parent, UiRect(10f, 40f, 20f, 20f), listOf(
            UiRect(10f, 5f, 20f, 20f), UiRect(10f, 75f, 20f, 20f)), false)
        assertEquals(0f, vertical.snap(2f, 0f, 0, 0, 5f).delta)
    }
}
