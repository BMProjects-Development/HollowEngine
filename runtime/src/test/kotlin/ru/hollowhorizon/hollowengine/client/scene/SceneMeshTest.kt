package ru.hollowhorizon.hollowengine.client.scene

import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.BuiltInMeshData
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.BuiltInMeshes
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.modelMeshesOrNull
import ru.hollowhorizon.hollowengine.client.models.renderModel
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.render.collectDraws
import ru.hollowhorizon.hollowengine.client.vfx.render.SceneMeshDraw
import ru.hollowhorizon.hollowengine.client.vfx.render.meshesOrNull
import ru.hollowhorizon.hollowengine.common.scene.ComponentRegistry
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.models.BuiltInMeshIds
import ru.hollowhorizon.hollowengine.common.models.MaterialInstance
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.models.MaterialState
import ru.hollowhorizon.hollowengine.common.scene.componentAddressOf
import ru.hollowhorizon.hollowengine.common.scene.TestComponentTypes
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.MeshGeometry
import ru.hollowhorizon.hollowengine.common.models.ProceduralMeshRegistry
import ru.hollowhorizon.hollowengine.common.scene.SceneComponentData
import ru.hollowhorizon.hollowengine.common.scene.SceneEdit
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.scene.applyTo
import ru.hollowhorizon.hollowengine.api.schema.ComponentCodec
import ru.hollowhorizon.hollowengine.common.scene.edited
import ru.hollowhorizon.hollowengine.common.scene.editComponentData
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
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
    fun `mesh draws on a plain node and an imported bone directly via Renderable`() {
        val type = "test:scene_mesh".rl
        ComponentRegistry.register(type, Mesh::class, synced = true)
        try {
            val context = ClientSceneContext()
            Scene(context).use { scene ->
                val node = scene.create("plane")
                val mesh = Mesh(BuiltInMeshIds.PLANE)
                val binding = node.attach(mesh)
                val bytes = ByteArrayOutputStream().also(ScenePrefab.capture(node)::write).toByteArray()
                val prefab = ScenePrefab.read(bytes.inputStream())
                assertEquals(BuiltInMeshIds.PLANE, collect(scene).single().geometry.id)
                val world = RenderFrame(worldGeometry = true)
                scene.collectDraws(world, Matrix4f(), 71)
                assertTrue(world.modelMeshesOrNull()?.isEmpty == false)
                assertTrue(world.meshesOrNull()?.draws.isNullOrEmpty())
                assertEquals(BuiltInMeshIds.PLANE, collect(scene).single().geometry.id)

                renderModel(NodeDefinition(0, "hand", mutableListOf(), TrsTransformF().translate(3f, 0f, 0f))).use { model ->
                    val bone = model.sceneRoot.children.single()
                    val modelScene = model.sceneRoot.scene
                    prefab.applyTo(bone)
                    assertEquals(mesh.source, (bone.component(binding) as Mesh).source)

                    val first = collect(modelScene).single()
                    assertEquals(3f, first.matrix.m30())
                    assertEquals(71, first.light)

                    val tint = Color(1f, 0f, 0f, 0.5f)
                    val next = SceneComponentData.encode(
                        mesh.edited { material = MaterialRef.Inline(MaterialSpec(colors = mapOf("Tint" to tint))) },
                        true,
                        syncOnly = true,
                    )
                    val edit = SceneEdit.Component(bone.address, binding, bone.editComponentData(binding, true), next)
                    assertTrue(edit.applyTo(model.sceneRoot, syncOnly = true))
                    assertEquals(tint, collect(modelScene).single().color)
                    assertTrue(edit.inverse().applyTo(model.sceneRoot, syncOnly = true))
                    assertEquals(Color.WHITE, collect(modelScene).single().color)

                    bone.enabled = false
                    assertTrue(collect(modelScene).isEmpty())
                    bone.enabled = true
                    assertEquals(1, collect(modelScene).size)
                    bone.detach(binding)
                    assertTrue(collect(modelScene).isEmpty())
                }
            }
        } finally {
            ComponentRegistry.unregister(type)
        }
    }

    @Test
    fun `procedural mesh registry is extensible and shared with particle renderers`() {
        assertSame(BuiltInMeshes.of(Mesh().geometry!!), BuiltInMeshes.of(VfxCubeSpec().geometry))
        assertSame(
            BuiltInMeshes.of(Mesh(BuiltInMeshIds.SPHERE, segments = 12).geometry!!),
            BuiltInMeshes.of(VfxSphereSpec(segments = 12).geometry),
        )
        assertSame(
            BuiltInMeshes.of(Mesh(BuiltInMeshIds.CYLINDER, segments = 10, caps = false).geometry!!),
            BuiltInMeshes.of(VfxCylinderSpec(segments = 10, caps = false).geometry),
        )
        val plane = BuiltInMeshes.of(Mesh(BuiltInMeshIds.PLANE).geometry!!)
        assertTrue(plane.indices.contentEquals(intArrayOf(0, 1, 2, 0, 2, 3)))

        val customId = "test:pyramid".rl
        val customBounds = Bounds3f(Vec3f(-1f, 0f, -1f), Vec3f(1f, 2f, 1f))
        val customData = BuiltInMeshData(FloatArray(BuiltInMeshData.FLOATS * 3), intArrayOf(0, 1, 2))
        ProceduralMeshRegistry.register(ProceduralMeshRegistry.Entry(customId, { _, _ -> customBounds }))
        BuiltInMeshes.register(customId) { customData }
        try {
            val mesh = Mesh(customId)
            assertEquals(customBounds, mesh.localBounds())
            assertSame(customData, BuiltInMeshes.of(MeshGeometry.of(customId)))
        } finally {
            BuiltInMeshes.unregister(customId)
            ProceduralMeshRegistry.unregister(customId)
        }
    }

    @Test
    fun `procedural mesh resolves the referenced instance and its render settings`() {
        TestComponentTypes().use { types ->
            types.register(MaterialInstance::class)
            types.register("test:scene_mesh_mat".rl, Mesh::class, synced = true)
            Scene(ClientSceneContext()).use { scene ->
                val node = scene.create("bar")
                val slot = MaterialInstance("gold", MaterialSpec(
                    textures = mapOf("Albedo" to "test:textures/gold.png"),
                    colors = mapOf("Tint" to Color.fromHex("#FFAA00")),
                    state = MaterialState(cull = false, depthWrite = false),
                ))
                node.attach(slot)
                node.attach(Mesh(BuiltInMeshIds.CUBE, material = MaterialRef.Instance(node.componentAddressOf(slot))))
                val draw = collect(scene).single()
                assertEquals("test:textures/gold.png", draw.material.texture)
                assertEquals(1f, draw.color.r, 0.01f)
                assertEquals(0f, draw.color.b, 0.01f)
                assertEquals(false, draw.material.cull)
                assertEquals(false, draw.material.depthWrite)
            }
        }
    }

    private fun collect(scene: Scene): List<SceneMeshDraw> {
        val toPanel = Matrix4f().translation(2f, 0f, 0f)
        val frame = RenderFrame(isPreview = true, viewToPreview = Matrix4f(toPanel).invert())
        scene.collectDraws(frame, toPanel, 71)
        return frame.meshesOrNull()?.draws.orEmpty().filterIsInstance<SceneMeshDraw>()
    }
}
