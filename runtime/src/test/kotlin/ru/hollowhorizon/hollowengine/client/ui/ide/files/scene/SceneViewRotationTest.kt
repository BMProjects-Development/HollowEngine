package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import kotlinx.coroutines.flow.MutableStateFlow
import ru.hollowhorizon.hollowengine.client.editor.GizmoEditMode
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelScene
import ru.hollowhorizon.hollowengine.client.scene.*
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileDrag
import ru.hollowhorizon.hollowengine.common.models.ModelArmature
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.*
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import kotlin.test.*

class SceneViewRotationTest : SceneEditorFixture() {
    @Test
    fun `a placement edit refreshes the mounted model including its cached draw matrices`() = editor {
        TestComponentTypes().use { types ->
            types.register(ModelArmature::class)
            val bone = NodeDefinition(0, "joint", mutableListOf(), TrsTransformF().translate(1f, 0f, 0f))
            val flow = MutableStateFlow(Model(0, listOf(ModelScene(listOf(bone))), emptySet()))
            val saved = testModelFlowResolver
            testModelFlowResolver = { if (it == "test:models/robot.gltf") flow else saved?.invoke(it) }
            try {
                assertTrue(dropUiAsset(this, root, HollowIdeFileDrag("assets/test/models/robot.gltf")))
                val view = root.child("robot")!!
                val node = view.children.single()
                selectNode(node.address)
                fun sync() {
                    preview.sync(vfxDocument, "")
                    viewportRoot!!.ensureModelsReady()
                }
                sync()
                val display = preview.node(node.address)!!
                val mount = assertNotNull(findEnclosingModelMount(display))
                val joint = assertNotNull(mount.findNode("joint"))
                val version = mount.poseVersion
                val rotation = Vec3f(0f, 90f, 0f)
                vfxDocument.editNodePose(node.address, VfxBranch.nodeTransform(node).copy(rotation = rotation))
                sync()
                assertEquals(-1f, joint.worldTransform.m23, 0.0001f)
                assertNotEquals(version, mount.poseVersion)
                val turned = mount.poseVersion
                val gizmo = SceneObjectGizmoTarget(prefabDocument, node)
                gizmo.place(gizmo.values.copy(rotation = QuatF.IDENTITY), GizmoEditMode.ROTATE)
                sync()
                assertEquals(1f, joint.worldTransform.m03, 0.0001f)
                assertNotEquals(turned, mount.poseVersion)
            } finally {
                testModelFlowResolver = saved
            }
        }
    }

    @Test
    fun `the 3D gizmo ignores rotations of the UI ancestors`() = editor {
        assertTrue(dropUiAsset(this, root, HollowIdeFileDrag("assets/test/models/robot.gltf")))
        val view = root.child("robot")!!
        view.localTransform.rotate(35f.deg, Vec3f.Z_AXIS)
        val node = view.children.single()
        val gizmo = SceneObjectGizmoTarget(prefabDocument, node)
        assertEquals(QuatF.IDENTITY, gizmo.values.rotation)
        val turn = eulerRotationXyz(Vec3f(0f, 90f, 0f))
        gizmo.place(gizmo.values.copy(rotation = turn), GizmoEditMode.ROTATE)
        assertEquals(1f, turn.dot(node.localTransform.rotation), 0.0001f)
    }
}
