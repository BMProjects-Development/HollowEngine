package ru.hollowhorizon.hollowengine.client.models

import org.joml.Matrix4f
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.*
import ru.hollowhorizon.hollowengine.client.models.internal.v2.ClientMesh
import ru.hollowhorizon.hollowengine.client.models.internal.v2.MeshSurface
import ru.hollowhorizon.hollowengine.client.render.RenderView
import ru.hollowhorizon.hollowengine.client.render.lighting.SceneLights
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.sharedLayer
import ru.hollowhorizon.hollowengine.client.ui.inspector.materialSpecOrNull
import ru.hollowhorizon.hollowengine.common.attachments.sync.SceneFieldSync
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.common.ui.scene.textureOutputsOf
import kotlin.test.*

class MeshLayersTest {
    private fun withMeshes(block: (SceneObject) -> Unit) {
        TestComponentTypes().use { types ->
            types.register(Mesh::class)
            types.register(MaterialInstance::class)
            Scene(ClientSceneContext()).use { block(it.create("model")) }
        }
    }

    private fun SceneObject.surface(mesh: Mesh): MeshSurface {
        val id = attach(mesh)
        return assertNotNull(assertIs<ClientMesh>(component(id)).renderSurface())
    }

    private data class Pass(val index: Int, val ordered: Boolean, val material: PbrMaterial, val offset: PbrMaterial?)

    private fun MeshSurface.passes(shadow: Boolean = false, opacity: Float = 1f) = buildList {
        forEachPass(shadow, opacity, false) { pass, material, ordered, offset ->
            add(Pass(pass, ordered, material, offset))
        }
    }

    @Test
    fun `a transparent layer orders later opaque layers while each shadow caster stays independent`() = withMeshes { node ->
        val base = MaterialRef.Inline(MaterialSpec(state = MaterialState(castShadow = false)))
        val glow = MaterialRef.Inline(MaterialSpec(state = MaterialState(
            blend = MaterialBlend.ADDITIVE, cull = false, depthWrite = false, castShadow = false,
        )))
        val coat = MaterialRef.Inline(MaterialSpec(state = MaterialState(depthTest = false)))
        val surface = node.surface(Mesh(material = base, layers = listOf(glow, coat, glow)))
        val passes = surface.passes()
        assertEquals(listOf(0, 1, 2, 3), passes.map { it.index })
        assertEquals(listOf(false, true, true, true), passes.map { it.ordered })
        assertTrue(passes[1].material.doubleSided)
        assertFalse(passes[1].material.depthWrite)
        assertFalse(passes[2].material.depthTest)
        assertEquals(MaterialBlend.OPAQUE, passes[2].material.blend)
        assertEquals(listOf(2), surface.passes(shadow = true).map { it.index })
        assertTrue(surface.passes(opacity = 0.5f).all { it.ordered && it.material.color.a == 0.5f })
        val modifier = MeshSurface(surface.primitive, node, surface.material, ::emptyMap, materialSource = surface)
        assertEquals(passes, modifier.passes())
    }

    @Test
    fun `a volume can replace the surface or accompany it without painting a fallback or casting a phantom shadow`() {
        val path = "test:layers/volume.material"
        val surface = ShaderNodeLibrary.defaultSurface()
        val combined = surface.copy(
            nodes = surface.nodes + ShaderGraphNode("fog", ShaderNodeLibrary.PRINCIPLED_VOLUME),
            links = surface.links + ShaderGraphLink("fog", "Volume", "output", "Volume"),
        )
        val volume = combined.copy(links = combined.links.filterNot { it.to == "output" && it.input == "Surface" })
        try {
            ShaderMaterials.changed(path, volume)
            withMeshes { node ->
                val ref = MaterialRef.Resource(path)
                val only = node.surface(Mesh(material = ref))
                val pass = only.passes().single()
                assertTrue(pass.material.hasVolume)
                assertFalse(pass.material.hasSurface)
                assertTrue(only.passes(shadow = true).isEmpty())
                val layers = node.surface(Mesh(layers = listOf(ref)))
                assertEquals(MeshExtent.VOLUME, node.scene.meshExtent(includeVolumes = true))
                assertEquals(MeshExtent.BOUNDED, node.scene.meshExtent(includeVolumes = false))
                assertEquals(listOf(0), layers.passes(shadow = true).map { it.index })
                ShaderMaterials.changed(path, combined)
                assertTrue(only.passes().single().material.hasSurface)
                assertEquals(listOf(0, 1), layers.passes(shadow = true).map { it.index })
                ShaderMaterials.changed(path, surface)
                assertEquals(MeshExtent.BOUNDED, node.scene.meshExtent(includeVolumes = true))
                assertFalse(only.passes().single().material.hasVolume)
            }
        } finally {
            ShaderMaterials.changed(path, null)
        }
    }

    @Test
    fun `a shell beyond the camera edge keeps its volume without drawing the culled surface or its shadow`() {
        val path = "test:layers/aura.material"
        val base = ShaderNodeLibrary.defaultSurface()
        val fog = ShaderGraphNode("fog", ShaderNodeLibrary.PRINCIPLED_VOLUME, options = mapOf("volume_mode" to "shell"))
        val combined = base.copy(
            nodes = base.nodes + fog,
            links = base.links + ShaderGraphLink("fog", "Volume", "output", "Volume"),
        )
        val frustum = ModelFrustum().apply { set(Matrix4f(), Matrix4f()) }
        val camera = RenderView(Matrix4f(), Matrix4f())
        val shadow = RenderView(Matrix4f(), Matrix4f(), isShadow = true)
        val inside = Matrix4f()
        val outside = Matrix4f().translation(1.6f, 0f, 0f)
        fun MeshSurface.draws(view: RenderView, transform: Matrix4f) = buildList {
            val visible = frustum.boundsVisible(this@draws, transform)
            submitPasses(view, ModelRenderParams(overlay = 0), transform, null, boundsVisible = visible) { pass, _, _ ->
                add(pass)
            }
        }
        try {
            ShaderMaterials.changed(path, combined)
            withMeshes { node ->
                val mesh = node.surface(Mesh(layers = listOf(MaterialRef.Resource(path))))
                SceneLights.preview(null, null, Vector3f(), Matrix4f(), Matrix4f()).use {
                    assertFalse(frustum.boundsVisible(mesh, outside))
                    assertTrue(mesh.hasPassFor(camera, boundsVisible = false))
                    assertFalse(mesh.hasPassFor(shadow, boundsVisible = false))
                    for (view in listOf(camera, shadow)) {
                        assertEquals(listOf(0, 1), mesh.draws(view, inside))
                        assertTrue(mesh.draws(view, outside).isEmpty())
                    }
                    val offset = mapOf(SurfaceOutputs.VERTEX_OFFSET to listOf(-1f, 0f, 0f))
                    ShaderMaterials.changed(path, combined.copy(nodes = combined.nodes.map {
                        if (it.id == "output") it.copy(values = offset) else it
                    }))
                    assertEquals(MeshExtent.DISPLACED, node.scene.meshExtent(includeVolumes = true))
                    assertEquals(MeshExtent.DISPLACED, node.scene.meshExtent(includeVolumes = false))
                    for (view in listOf(camera, shadow)) {
                        assertTrue(mesh.hasPassFor(view, boundsVisible = false))
                        assertEquals(listOf(1), mesh.draws(view, outside))
                    }
                }
            }
        } finally {
            ShaderMaterials.changed(path, null)
        }
    }

    @Test
    fun `additional volumes follow the base vertex offset until they supply their own`() {
        val base = "test:layers/deformed.material"
        val layer = "test:layers/shell.material"
        val output = ShaderGraphNode("output", ShaderNodeLibrary.MATERIAL_OUTPUT)
        val moved = output.copy(values = mapOf(SurfaceOutputs.VERTEX_OFFSET to listOf(1f, 0f, 0f)))
        val surface = ShaderNodeLibrary.defaultSurface()
        val fog = ShaderGraphNode("fog", ShaderNodeLibrary.PRINCIPLED_VOLUME)
        val volume = ShaderGraph(nodes = listOf(fog, output), links = listOf(ShaderGraphLink("fog", "Volume", "output", "Volume")))
        try {
            ShaderMaterials.changed(base, surface.copy(nodes = surface.nodes.map { if (it.id == output.id) moved else it }))
            ShaderMaterials.changed(layer, volume)
            withMeshes { node ->
                val mesh = node.surface(Mesh(material = MaterialRef.Resource(base), layers = listOf(MaterialRef.Resource(layer))))
                val passes = mesh.passes()
                assertSame(passes.first().material, passes.last().offset)
                ShaderMaterials.changed(layer, volume.copy(nodes = listOf(fog, moved)))
                val last = mesh.passes().last()
                assertSame(last.material, last.offset)
            }
        } finally {
            ShaderMaterials.changed(layer, null)
            ShaderMaterials.changed(base, null)
        }
    }

    @Test
    fun `mesh assignment shares the live instance and skips a disabled layer without changing the base`() = withMeshes { root ->
        val id = root.attach(MaterialInstance("cloud", MaterialSpec(arguments = mapOf("Density" to 0.3f))))
        val material = assertIs<MaterialInstance>(root.component(id))
        val surfaces = listOf("arm", "head").map { name ->
            val owner = root.create(name)
            val mesh = Mesh(material = MaterialRef.Resource("test:base.material"))
            val config = ComponentConfig.snapshot(mesh)
            val ref = assertNotNull(config.sharedLayer(owner, root, id))
            assertSame(material, ref.target.resolveComponent(owner))
            assertNull(config.with(Mesh::layers, listOf(ref)).sharedLayer(owner, root, id))
            assertNull(config.with(Mesh::material, ref).sharedLayer(owner, root, id))
            mesh.layers = listOf(ref)
            owner.surface(mesh)
        }
        assertSame(surfaces.first().volumeGroup(1), surfaces.last().volumeGroup(1))
        assertNotEquals(surfaces.first().volumeGroup(0), surfaces.last().volumeGroup(0))
        for (mesh in surfaces) assertEquals(0.3f, mesh.passes().last().material.surface.arguments["Density"])
        root.setComponentEnabled(id, false)
        for (mesh in surfaces) assertEquals("test:base.material", mesh.passes().single().material.surface.graph)
        material.material = material.material.copy(arguments = mapOf("Density" to 0.8f))
        root.setComponentEnabled(id, true)
        for (mesh in surfaces) assertEquals(0.8f, mesh.passes().last().material.surface.arguments["Density"])
    }

    @Test
    fun `layer deltas preserve order animation paths and texture dependencies in live and document components`() {
        TestComponentTypes().use { types ->
            types.register(Mesh::class)
            types.register(MaterialInstance::class)
            Scene(SceneContext.SERVER).use { server ->
                val root = server.create("model")
                val common = MaterialInstance()
                root.attach(common)
                val ref = MaterialRef.Instance(root.componentAddressOf(common))
                val source = TextureSource.Output(ref.target, MaterialInstance.NORMAL)
                val inline = MaterialRef.Inline(MaterialSpec(
                    arguments = mapOf("Heat" to 0.5f), textures = mapOf("Preview" to source),
                ))
                val mesh = Mesh(layers = listOf(ref, inline))
                val id = root.attach(mesh)
                val sync = SceneFieldSync()
                server.onChanged.register { sync.record(it) }
                Scene(SceneContext.CLIENT_DATA).use { client ->
                    val mirror = client.create(root.name)
                    sync.baseline(root).applyTo(mirror)
                    val received = assertIs<Mesh>(mirror.component(id))
                    val config = ComponentConfig.snapshot(received)
                    val expected = listOf(TextureSource.Output(ref.target, MaterialInstance.COLOR), source)
                    assertEquals(expected, textureOutputsOf(received))
                    assertEquals(expected, textureOutputsOf(config))
                    assertEquals(inline.material, config.materialSpecOrNull(1))
                    assertNull(config.materialSpecOrNull(0))
                    assertContentEquals(floatArrayOf(0.5f), ComponentFields.read(config, "layers.1.material.arguments.Heat"))
                    mesh.layers = listOf(inline, MaterialRef.Resource("test:layers/body.material"), ref)
                    assertNotNull(sync.drain(root)).applyTo(mirror)
                    assertEquals(mesh.layers, received.layers)
                    assertEquals(inline.material, received.materialSpecOrNull(0))
                    assertContentEquals(floatArrayOf(0.5f), ComponentFields.read(received, "layers.0.material.arguments.Heat"))
                    mesh.layers = emptyList()
                    assertNotNull(sync.drain(root)).applyTo(mirror)
                    assertTrue(received.layers.isEmpty())
                    assertTrue(textureOutputsOf(received).isEmpty())
                }
            }
        }
    }
}
