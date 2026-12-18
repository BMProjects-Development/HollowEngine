package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.jupiter.api.io.TempDir
import ru.hollowhorizon.hollowengine.client.editor.GizmoEditMode
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelScene
import ru.hollowhorizon.hollowengine.client.scene.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.*
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.models.ModelArmature
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.*
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*

class SceneBonePlacementTest {
    @Test
    fun `gizmo and inspector edit an unkeyed model bone while a clip is open`(@TempDir dir: Path) {
        val asset = "test:models/bone_editor.gltf"
        val arm = NodeDefinition(0, "RightArm", mutableListOf(), TrsTransformF().translate(1f, 0f, 0f))
        val model = Model(0, listOf(ModelScene(listOf(arm))), emptySet())
        val flow = MutableStateFlow(model)
        val saved = testModelFlowResolver
        testModelFlowResolver = { if (it == asset) flow else saved?.invoke(it) }
        try {
            TestComponentTypes().use { types ->
                types.register(ModelArmature::class)
                ModelPrefabImporter.setProvider { location -> model.takeIf { location.toString() == asset } }.use {
                    val path = dir.resolve("greeting.anim")
                    Files.write(path, AnimationFormat.write(AnimationAsset(duration = 5f)))
                    val empty = ScenePrefab.empty().withBase(asset).bytes()
                    val edited = edit(empty, path) {
                        val bone = root.child("RightArm")!!
                        val gizmo = assertNotNull(gizmoTarget(bone.address))
                        gizmo.place(gizmo.values.copy(translation = Vec3f(3f, 0f, 0f)), GizmoEditMode.TRANSLATE)
                        assertEquals(3f, bone.localTransform.translation.x)
                        assertEquals(3f, displayed().translation.x)
                        vfxDocument.editNodePose(bone.address, VfxBranch.nodeTransform(bone).copy(
                            rotation = Vec3f(0f, 0f, 90f), scale = Vec3f(2f, 2f, 2f),
                        ))
                        assertEquals(2f, displayed().scale.x)
                        assertEquals(1f, displayed().rotation.dot(eulerRotationXyz(Vec3f(0f, 0f, 90f))), 0.0001f)
                        assertTrue(prefabDocument.history.undo())
                        assertEquals(1f, displayed().scale.x)
                        assertTrue(prefabDocument.history.undo())
                        assertEquals(1f, displayed().translation.x)
                        assertTrue(prefabDocument.history.redo())
                        assertEquals(3f, displayed().translation.x)
                        assertFalse(animations.document!!.isModified)
                    }
                    edit(edited, path) {
                        val bone = root.child("RightArm")!!
                        assertEquals(3f, displayed().translation.x)
                        val reset = assertNotNull(gizmoTarget(bone.address))
                        assertTrue(reset.reset(GizmoEditMode.TRANSLATE))
                        assertEquals(1f, displayed().translation.x)
                        assertTrue(prefabDocument.history.undo())
                        assertEquals(3f, displayed().translation.x)

                        animations.session!!.timeline.isRecording = true
                        val recorder = assertNotNull(gizmoTarget(bone.address))
                        recorder.place(recorder.values.copy(translation = Vec3f(5f, 0f, 0f)), GizmoEditMode.TRANSLATE)
                        assertEquals(5f, displayed().translation.x)
                        assertEquals(3f, bone.localTransform.translation.x)
                        val track = animations.document!!.animation.nodes.single()
                        assertEquals(2f, track.curves.single().keys.single().value)
                        assertTrue(prefabDocument.history.undo())
                        assertEquals(3f, displayed().translation.x)
                    }
                    edit(empty, path) { assertEquals(1f, displayed().translation.x) }
                }
            }
        } finally {
            testModelFlowResolver = saved
        }
    }

    private fun edit(bytes: ByteArray, path: Path, test: SceneEditorState.() -> Unit): ByteArray =
        HollowIdePrefabDocument(bytes).use { doc ->
            val editor = SceneEditorState(doc, HollowIdeVfxDocument(doc), false)
            try {
                editor.preview.sync(editor.vfxDocument, "")
                editor.preview.previewRoot!!.ensureModelsReady()
                editor.animations.select(SceneAnimOption("greeting", path.toString(), "test:greeting.anim", true))
                editor.selectNode(editor.root.child("RightArm")!!.address)
                editor.displayed()
                editor.test()
                doc.encode()
            } finally {
                editor.animations.close()
                editor.ui.close()
                editor.preview.close()
            }
        }

    private fun SceneEditorState.displayed(): TrsTransformF {
        preview.sync(vfxDocument, "")
        preview.previewRoot!!.ensureModelsReady()
        repeat(2) { animations.stepPreview(0f) }
        return preview.node(root.child("RightArm")!!.address)!!.localTransform
    }
}
