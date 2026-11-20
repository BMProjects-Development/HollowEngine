package ru.hollowhorizon.hollowengine.client.scene

import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.BuiltInMeshes
import ru.hollowhorizon.hollowengine.client.models.renderModel
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.vfx.render.SceneMeshDraw
import ru.hollowhorizon.hollowengine.client.vfx.render.meshesOrNull
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentSyncPolicy
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.MeshShape
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneComponentData
import ru.hollowhorizon.hollowengine.common.scene.SceneEdit
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.scene.applyTo
import ru.hollowhorizon.hollowengine.common.scene.editComponentData
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.VfxCubeSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxCylinderSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxSphereSpec
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SceneMeshTest {
    @Test
    fun `mesh draws on a plain node and an imported bone through the same component`() {
        val type = "test:scene_mesh".rl
        ComponentDescriptorRegistry.register(
            ComponentDescriptor(type, Mesh::class, Mesh.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
        )
        try {
            ClientSceneContext.registerSystem(Mesh::class, ::SceneMeshes).use {
                val context = ClientSceneContext()
                Scene(context).use { scene ->
                    val node = scene.create("plane")
                    val mesh = Mesh(shape = MeshShape.PLANE)
                    val binding = node.attach(mesh)
                    val bytes = ByteArrayOutputStream().also(ScenePrefab.capture(node)::write).toByteArray()
                    val prefab = ScenePrefab.read(bytes.inputStream())
                    assertEquals(MeshShape.PLANE, collect(context).single().geometry.shape)

                    renderModel(NodeDefinition(0, "hand", mutableListOf(), TrsTransformF().translate(3f, 0f, 0f))).use { model ->
                        val bone = model.sceneRoot.children.single()
                        val modelContext = model.sceneRoot.scene.context as ClientSceneContext
                        prefab.applyTo(bone)
                        assertEquals(mesh, bone.component(binding))

                        val first = collect(modelContext).single()
                        assertEquals(3f, first.matrix.m30())
                        assertEquals(71, first.light)

                        val tint = Color(1f, 0f, 0f, 0.5f)
                        val next = SceneComponentData.encode(mesh.copy(color = tint), true, syncOnly = true)
                        val edit = SceneEdit.Component(bone.address, binding, bone.editComponentData(binding, true), next)
                        assertTrue(edit.applyTo(model.sceneRoot, syncOnly = true))
                        assertEquals(tint, collect(modelContext).single().color)
                        assertTrue(edit.inverse().applyTo(model.sceneRoot, syncOnly = true))
                        assertEquals(mesh.color, collect(modelContext).single().color)

                        bone.setEnabled(false)
                        assertTrue(collect(modelContext).isEmpty())
                        bone.setEnabled(true)
                        assertEquals(1, collect(modelContext).size)
                        bone.detach(binding)
                        assertTrue(collect(modelContext).isEmpty())
                    }
                }
            }
        } finally {
            ComponentDescriptorRegistry.unregisterDescriptor(type)
        }
    }

    @Test
    fun `legacy particle primitives reuse the geometry of scene meshes`() {
        assertSame(BuiltInMeshes.of(Mesh().geometry), BuiltInMeshes.of(VfxCubeSpec().geometry))
        assertSame(
            BuiltInMeshes.of(Mesh(MeshShape.SPHERE, segments = 12).geometry),
            BuiltInMeshes.of(VfxSphereSpec(segments = 12).geometry),
        )
        assertSame(
            BuiltInMeshes.of(Mesh(MeshShape.CYLINDER, segments = 10, caps = false).geometry),
            BuiltInMeshes.of(VfxCylinderSpec(segments = 10, caps = false).geometry),
        )
        val plane = BuiltInMeshes.of(Mesh(MeshShape.PLANE).geometry)
        assertTrue(plane.indices.contentEquals(intArrayOf(0, 1, 2, 0, 2, 3)))

        val primitive = BuiltInMeshes.toPrimitive(Mesh(MeshShape.CUBE).geometry)
        assertEquals(24, primitive.positions?.size)
        assertEquals(36, primitive.indices?.size)
        assertEquals(Pair(-0.5f, 0.5f), primitive.localBounds?.let { it.min.x to it.max.x })
    }

    private fun collect(context: ClientSceneContext): List<SceneMeshDraw> {
        val toPanel = Matrix4f().translation(2f, 0f, 0f)
        val frame = RenderFrame(isPreview = true, viewToPreview = Matrix4f(toPanel).invert())
        context.collect(frame, toPanel, 71)
        context.collect(frame, toPanel, 71)
        return frame.meshesOrNull()?.draws.orEmpty().filterIsInstance<SceneMeshDraw>()
    }
}
