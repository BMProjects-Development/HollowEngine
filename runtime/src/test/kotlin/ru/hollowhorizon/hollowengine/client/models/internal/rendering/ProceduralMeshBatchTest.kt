package ru.hollowhorizon.hollowengine.client.models.internal.rendering

import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.client.models.internal.v2.ClientMesh
import ru.hollowhorizon.hollowengine.client.models.internal.v2.MeshSurface
import ru.hollowhorizon.hollowengine.client.render.RenderView
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.utils.InstancingEntityInfo
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import kotlin.test.*

class ProceduralMeshBatchTest {
    private fun withScene(test: Scene.() -> Unit) {
        TestComponentTypes().use { types ->
            types.register(Mesh::class)
            Scene(ClientSceneContext()).use(test)
        }
    }

    private fun Scene.surface(mesh: Mesh, depth: Float = 0f): MeshSurface {
        val node = create("mesh${children.size}")
        node.localTransform.translate(0f, 0f, -depth)
        val id = node.attach(mesh)
        return assertNotNull(assertIs<ClientMesh>(node.component(id)).renderSurface())
    }

    private fun ModelDrawQueue.enqueue(surface: MeshSurface, id: Int = 0) {
        val view = RenderView(Matrix4f(), Matrix4f(), isShadow = localShadow)
        submit(surface, Matrix4f().translation(id.toFloat(), 0f, 0f), id, ModelRenderParams(overlay = id), view,
            boundsVisible = true, currentView = view.modelView, info = InstancingEntityInfo(entity = id))
    }

    private class Batch(val key: StaticBatchKey, val instances: List<StaticInstance>, val translucent: Boolean)

    private fun ModelDrawQueue.batches(): List<Batch> = buildList {
        forEachBatch({ groups, translucent ->
            for ((key, instances) in groups) add(Batch(key, instances.toList(), translucent))
        }, { fail("Procedural meshes reached the standalone draw path") })
    }

    @Test
    fun `shared procedural shapes retain individual placement lighting and IDs in each view`() = withScene {
        val cylinders = List(16) { surface(Mesh(BuiltInMeshIds.CYLINDER), depth = it.toFloat()) }
        val cubes = List(3) { surface(Mesh(BuiltInMeshIds.CUBE, segments = it + 4)) }
        for (shadow in listOf(false, true)) {
            val queue = ModelDrawQueue(localShadow = shadow)
            cylinders.forEachIndexed { index, surface ->
                queue.enqueue(surface, index)
                cubes.getOrNull(index)?.let { queue.enqueue(it) }
            }
            val batches = queue.batches()
            assertEquals(listOf(cylinders.size, cubes.size), batches.map { it.instances.size })
            batches.first().instances.forEachIndexed { index, instance ->
                val transform = instance.slotTransform(0, InstancedShaderLayoutMode.FIXED).modelView
                assertEquals(index.toFloat(), transform.m30())
                assertEquals(-index.toFloat(), transform.m32(), 1e-6f)
                assertEquals(index, instance.light)
                assertEquals(index, instance.overlay)
                assertEquals(index, instance.entityInfo.entity)
            }
            queue.clear()
            assertFalse(queue.hasDraws)
        }
    }

    @Test
    fun `pass state and topology separate batches while shadow filtering preserves eligible layers`() = withScene {
        val main = ModelDrawQueue()
        val shadow = ModelDrawQueue(localShadow = true)
        val tint = MaterialRef.Inline(MaterialSpec(state = MaterialState(cull = false, castShadow = false)))
        val layers = listOf(MaterialRef.Default, tint)
        val regular = Mesh(BuiltInMeshIds.CYLINDER, layers = layers)
        val surfaces = listOf(surface(regular), surface(Mesh(BuiltInMeshIds.CYLINDER, layers = layers)),
            surface(Mesh(BuiltInMeshIds.CYLINDER, caps = false)), surface(Mesh(BuiltInMeshIds.CYLINDER, material = tint)))
        for (surface in surfaces) {
            main.enqueue(surface)
            shadow.enqueue(surface)
        }
        assertEquals(listOf(0 to 2, 0 to 1, 0 to 1, 1 to 2, 2 to 2), main.batches().map { it.key.pass to it.instances.size })
        assertEquals(listOf(0 to 2, 0 to 1, 1 to 2), shadow.batches().map { it.key.pass to it.instances.size })
    }

    @Test
    fun `opaque draws cannot move across a mesh with disabled depth testing or writes`() = withScene {
        val regular = surface(Mesh())
        val queue = ModelDrawQueue()
        for (state in listOf(MaterialState(depthTest = false), MaterialState(depthWrite = false))) {
            val overlay = surface(Mesh(material = MaterialRef.Inline(MaterialSpec(state = state))))
            val plane = surface(Mesh(BuiltInMeshIds.PLANE, material = MaterialRef.Inline(MaterialSpec(state = state))))
            listOf(regular, overlay, overlay, plane, overlay, regular).forEachIndexed { id, mesh -> queue.enqueue(mesh, id) }
            val runs = queue.batches().map { batch -> batch.instances.map { it.light } }
            assertEquals(listOf(listOf(0), listOf(1, 2), listOf(3), listOf(4), listOf(5)), runs)
            queue.clear()
        }
    }

    @Test
    fun `translucent mesh instances merge only while adjacent after depth sorting`() = withScene {
        val glass = MaterialRef.Inline(MaterialSpec(state = MaterialState(blend = MaterialBlend.BLEND)))
        val queue = ModelDrawQueue()
        for (depth in listOf(1, 4, 2, 3)) {
            val shape = if (depth == 2) BuiltInMeshIds.PLANE else BuiltInMeshIds.CUBE
            queue.enqueue(surface(Mesh(shape, material = glass), depth.toFloat()), depth)
        }
        val batches = queue.batches()
        assertTrue(batches.all { it.translucent })
        assertEquals(listOf(listOf(4, 3), listOf(2), listOf(1)), batches.map { it.instances.map { instance -> instance.light } })
    }

    @Test
    fun `scene meshes share a batch with visible particles without losing per-particle attributes`() = withScene {
        val view = RenderView(Matrix4f(), Matrix4f())
        val queue = ModelDrawQueue()
        val stream = MeshInstanceStream(2, Matrix4f())
        Matrix4f().translation(3f, 0f, 0f).get(stream.transforms)
        Matrix4f().get(stream.transforms, StaticInstance.MATRIX_FLOATS)
        stream.colors.fill(1f)
        stream.colors[4] = 0.25f
        stream.lights[1] = 5
        queue.enqueue(surface(Mesh()))
        queue.submitInstances(surface(Mesh()), stream, ModelRenderParams.DEFAULT, view, cull = true,
            currentView = view.modelView, info = InstancingEntityInfo())
        val instances = queue.batches().single().instances
        assertEquals(listOf(0, 5), instances.map { it.light })
        assertEquals(listOf(1f, 0.25f), instances.map { it.color(0) })
        queue.clear()
        assertSame(stream, stream.acquire(1, Matrix4f()))
    }
}
