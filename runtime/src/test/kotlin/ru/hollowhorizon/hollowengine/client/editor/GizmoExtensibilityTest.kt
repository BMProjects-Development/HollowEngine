package ru.hollowhorizon.hollowengine.client.editor

import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Vector3f
import org.junit.jupiter.api.Test
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.ui.UiColor
import ru.hollowhorizon.hollowengine.client.ui.widgets.SceneViewportState
import ru.hollowhorizon.hollowengine.client.vfx.registerVfxDescriptorsForTest
import ru.hollowhorizon.hollowengine.common.colliders.Collider
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.vfx.VfxEmission
import ru.hollowhorizon.hollowengine.common.vfx.VfxEmitterSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxShape
import ru.hollowhorizon.hollowengine.common.vfx.VfxShapeKind
import ru.hollowhorizon.hollowengine.common.vfx.VfxValue
import java.util.*
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GizmoExtensibilityTest {
    private val registeredHandles = ArrayList<ExtensionHandle>()

    @BeforeTest
    fun registerDescriptors() {
        registeredHandles += registerVfxDescriptorsForTest(Decal::class.java, Collider::class.java)
    }

    @AfterTest
    fun unregisterDescriptors() {
        registeredHandles.forEach(ExtensionHandle::close)
        registeredHandles.clear()
    }

    private fun testProjector(): GizmoProjector = GizmoProjector().also {
        it.capture(
            view = Matrix4f(),
            projection = Matrix4f().perspective(1f, 800f / 600f, 0.05f, 100f),
            cameraPosition = Vec3(0.0, 0.0, 5.0),
            fovDegrees = 57.3f,
            width = 800f,
            height = 600f,
        )
    }

    @Test
    fun `custom GizmoTool axis handle drags with shift fine, ctrl snap, and escape cancel`() {
        val projector = testProjector()
        val session = GizmoSession(projector, GizmoSnapping.WORLD)
        var current = 1f
        var started = 1f
        var began = 0
        var ended = 0
        session.tools += object : GizmoTool {
            override val id: String = "test:linear"
            override fun build(gizmo: GizmoBuilder) {
                gizmo.axisHandle(
                    id = "custom-x",
                    origin = Vec3(current.toDouble(), 0.0, 0.0),
                    axis = Vec3(1.0, 0.0, 0.0),
                    color = UiColor(1f, 1f, 1f),
                    onBegin = {
                        began++
                        started = current
                    },
                    onDrag = { delta -> current = (started + delta).coerceAtLeast(0f) },
                    onCancel = { current = started },
                    onEnd = { ended++ },
                )
            }
        }

        val originPt = projector.project(1.0, 0.0, 0.0)
        val plusTwoPt = projector.project(3.0, 0.0, 0.0)
        assertTrue(originPt.onScreen && plusTwoPt.onScreen)

        session.hover(null, originPt.x, originPt.y)
        assertEquals("custom-x", session.hoveredCustom)

        assertTrue(session.press(null, originPt.x, originPt.y, GLFW.GLFW_MOUSE_BUTTON_LEFT))
        assertEquals(1, began)
        assertNotNull(session.customDrag)

        assertTrue(session.dragTo(plusTwoPt.x, plusTwoPt.y, GLFW.GLFW_MOD_CONTROL))
        assertEquals(3f, current, 0.05f)
        assertNotNull(session.readout())

        assertTrue(session.dragTo(plusTwoPt.x, plusTwoPt.y, GLFW.GLFW_MOD_SHIFT))
        assertEquals(1.2f, current, 0.02f)

        assertTrue(session.key(null, GLFW.GLFW_KEY_ESCAPE, 0, plusTwoPt.x, plusTwoPt.y))
        assertEquals(1f, current)
        assertEquals(1, ended)
        assertNull(session.customDrag)
    }

    @Test
    fun `ComponentGizmoRegistry provides interactive handles for VfxEmitterSpec, Decal, and Collider`() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("root")
            val vfxNode = root.create("emitter")
            val emitterId = vfxNode.attach(
                VfxEmitterSpec(
                    emission = VfxEmission(rate = VfxValue.Const(10f)),
                    shape = VfxShape(kind = VfxShapeKind.SPHERE, radius = VfxValue.Const(1f)),
                ),
            )
            val decalNode = root.create("decal")
            val decalId = decalNode.attach(Decal(width = 2f, length = 2f, reach = 1f))
            val colliderNode = root.create("collider")
            val colliderId = colliderNode.attach(Collider(size = Vec3f(2f, 1f, 2f)))

            var currentSelected: SceneObject = vfxNode
            var began = 0
            var ended = 0
            val host = object : SceneGizmoHost {
                override val root: SceneObject get() = root
                override val selectedNode: SceneObject get() = currentSelected
                override val selectedComponentId: UUID? = null
                override fun beginEdit() {
                    began++
                }

                override fun endEdit() {
                    ended++
                }

                override fun <T : Any> editComponent(node: SceneObject, componentId: UUID, next: T, mergeKey: String?) {
                    node.setComponent(componentId, next)
                }
            }

            val projector = testProjector()
            val session = GizmoSession(projector, GizmoSnapping.WORLD)

            // 1. VfxEmitterSpec sphere radius handle drags cleanly and cancels cleanly.
            val vfxFrame = session.customFrame(host)
            assertTrue(vfxFrame.guides.isNotEmpty())
            val radiusHandle = assertNotNull(vfxFrame.handles.firstOrNull { it.id.endsWith(":radius") })
            val vfxStartPt = projector.project(1.0, 0.0, 0.0)
            val vfxDragPt = projector.project(2.0, 0.0, 0.0)
            assertTrue(session.press(null, vfxStartPt.x, vfxStartPt.y, GLFW.GLFW_MOUSE_BUTTON_LEFT, host))
            assertTrue(session.dragTo(vfxDragPt.x, vfxDragPt.y, 0))
            val draggedEmitter = vfxNode.component(emitterId) as VfxEmitterSpec
            assertEquals(2f, (draggedEmitter.shape.radius as VfxValue.Const).value, 0.05f)
            assertTrue(session.release())
            assertEquals(1, began)
            assertEquals(1, ended)
            assertTrue(radiusHandle.id.isNotBlank())

            // 2. Decal emits volume/source/direction guides plus width, length, and reach handles.
            currentSelected = decalNode
            val decalFrame = session.customFrame(host)
            assertTrue(decalFrame.guides.isNotEmpty())
            assertTrue(decalFrame.handles.any { it.id.endsWith(":width") })
            assertTrue(decalFrame.handles.any { it.id.endsWith(":length") })
            assertTrue(decalFrame.handles.any { it.id.endsWith(":reach") })
            assertEquals(2f, (decalNode.component(decalId) as Decal).width)

            // 3. Collider emits oriented box wireframe + 3 axis size handles and drags size.x.
            currentSelected = colliderNode
            val colliderFrame = session.customFrame(host)
            assertEquals(12, colliderFrame.guides.size)
            assertTrue(colliderFrame.handles.any { it.id.endsWith(":size-x") })
            val colStartPt = projector.project(1.0, 0.0, 0.0)
            val colDragPt = projector.project(1.5, 0.0, 0.0)
            assertTrue(session.press(null, colStartPt.x, colStartPt.y, GLFW.GLFW_MOUSE_BUTTON_LEFT, host))
            assertTrue(session.dragTo(colDragPt.x, colDragPt.y, 0))
            assertEquals(3f, (colliderNode.component(colliderId) as Collider).size.x, 0.05f)
            assertTrue(session.release())
        }
    }

    @Test
    fun `SceneViewportState captures GizmoProjector consistently with its panel projection`() {
        val viewport =
            SceneViewportState(initialDistance = 5f, initialYaw = 0f, initialPitch = 0f, initialTargetY = 0f).apply {
                viewportWidth = 800f
                viewportHeight = 600f
            }
        val projector = GizmoProjector()
        viewport.captureProjector(projector)

        val panelMatrix = viewport.panelMatrix(800f, 600f)
        val pViewport = assertNotNull(viewport.project(panelMatrix, Vector3f(1f, 0.5f, 0f)))
        val pProjector = projector.project(1.0, 0.5, 0.0)
        assertTrue(pProjector.onScreen)
        assertEquals(pViewport.x, pProjector.x, 0.5f)
        assertEquals(pViewport.y, pProjector.y, 0.5f)
    }
}
