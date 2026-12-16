package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.jupiter.api.io.TempDir
import ru.hollowhorizon.hollowengine.client.editor.GizmoEditMode
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationData
import ru.hollowhorizon.hollowengine.client.models.internal.animations.interpolations.QuatStep
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelScene
import ru.hollowhorizon.hollowengine.client.scene.*
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileDrag
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.animation.AnimationClipPlacement
import ru.hollowhorizon.hollowengine.common.animation.AnimationFormat
import ru.hollowhorizon.hollowengine.common.models.ModelArmature
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.*
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*

class SceneViewRotationTest : SceneEditorFixture() {
    @Test
    fun `an imported effect keeps its placement override on an animated hand`(@TempDir dir: Path) = editor {
        TestComponentTypes().use { types ->
            types.register(ModelArmature::class)
            val hand = NodeDefinition(0, "hand", mutableListOf(), TrsTransformF())
            val turn = eulerRotationXyz(Vec3f(0f, 0f, 90f))
            val rotation = QuatStep(floatArrayOf(0f, 1f), arrayOf(turn, turn))
            val clip = AnimationClip("wave", nodes = mapOf(0 to AnimationData(null, rotation, null, null)))
            val flow = MutableStateFlow(Model(0, listOf(ModelScene(listOf(hand))), emptySet(), animations = listOf(clip)))
            val saved = testModelFlowResolver
            val assets = TestPrefabSource("test_placement")
            val id = "${assets.namespace}:vfx/fire.vfx".rl
            assets.files[id] = Scene(SceneContext.SERVER_DATA).use { scene ->
                val effect = scene.create("fire")
                effect.create("Flame").localTransform.translate(0f, 0.1f, 0f)
                effect.create("Smoke").localTransform.translate(0f, 0.45f, 0f)
                ScenePrefab.capture(effect)
            }
            ScenePrefabs.register(assets)
            testModelFlowResolver = { if (it == "test:models/actor.gltf") flow else saved?.invoke(it) }
            try {
                assertTrue(dropUiAsset(this, root, HollowIdeFileDrag("assets/test/models/actor.gltf")))
                val model = root.child("actor")!!.children.single()
                val effect = prefabDocument.addNode(assertNotNull(model.child("hand")), "effect")
                assertTrue(prefabDocument.edit(SceneEdit.Source(effect.address, null, SceneSource(id.toString()))))
                val smoke = assertNotNull(effect.child("Smoke")).address
                selectNode(smoke)
                val path = dir.resolve("hand.anim")
                val placement = AnimationClipPlacement(clip = "wave", target = root.targetAddressOf(model))
                Files.write(path, AnimationFormat.write(AnimationAsset(duration = 1f, clips = listOf(placement))))
                preview.sync(vfxDocument, "")
                viewportRoot!!.ensureModelsReady()
                animations.select(SceneAnimOption("hand", path.toString(), "test:hand.anim", true))
                fun checkPose(y: Float) {
                    preview.sync(vfxDocument, "")
                    repeat(2) { animations.stepPreview(0f) }
                    val target = assertNotNull(gizmoTarget(smoke))
                    assertEquals(-y, target.values.translation.x, 0.0001f)
                }
                checkPose(0.45f)
                vfxDocument.editNodePose(smoke, VfxBranch.nodeTransform(effect.child("Flame")!!))
                checkPose(0.1f)
                assertTrue(prefabDocument.history.undo())
                checkPose(0.45f)
                assertTrue(prefabDocument.history.redo())
                checkPose(0.1f)
                preview.invalidateSource()
                checkPose(0.1f)
            } finally {
                testModelFlowResolver = saved
                ScenePrefabs.unregister(assets.namespace)
            }
        }
    }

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
