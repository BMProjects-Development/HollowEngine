package ru.hollowhorizon.hollowengine.client.shadergraph

import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderInput.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeShaderGraphDocument
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxGraphMaterials
import kotlin.test.*

class ShaderGraphAssetsTest {
    @Test
    fun `editing presentation preserves mesh caches and independent graph analyses`() {
        val edited = "test:catalog/edited.material"
        val independent = "test:catalog/independent.material"
        val graph = ShaderNodeLibrary.defaultPbr()
        try {
            ShaderMaterials.changed(edited, graph)
            ShaderMaterials.changed(independent, graph)
            val programs = ShaderMaterials.programVersion
            val presentation = ShaderMaterials.version
            val cached = assertNotNull(ShaderMaterials.inspect(independent))
            val moved = graph.copy(nodes = graph.nodes.map { it.copy(x = it.x + 10f) })
            ShaderMaterials.changed(edited, moved)
            assertNotSame(presentation, ShaderMaterials.version)
            assertSame(programs, ShaderMaterials.programVersion)
            assertEquals(moved, ShaderMaterials.read(edited))
            ShaderMaterials.changed(edited, moved.withValue("pbr", "IOR", listOf(1.33f)))
            assertNotSame(programs, ShaderMaterials.programVersion)
            assertSame(cached, ShaderMaterials.inspect(independent))
        } finally {
            ShaderMaterials.changed(edited, null)
            ShaderMaterials.changed(independent, null)
        }
    }

    @Test
    fun `moving canvas nodes keeps previews while changing a value or preview mode refreshes them`() {
        val graph = ShaderNodeLibrary.defaultPbr()
        val doc = HollowIdeShaderGraphDocument("test.material", ShaderGraphFormat.write(graph).encodeToByteArray())
        val first = doc.previewRevision
        doc.edit { it.copy(nodes = it.nodes.map { node -> node.copy(x = node.x + 20f) }) }
        assertEquals(first, doc.previewRevision)
        doc.edit { it.withPreview("pbr", true) }
        val second = doc.previewRevision
        assertNotEquals(first, second)
        doc.edit { it.withValue("pbr", "IOR", listOf(1.33f)) }
        assertNotEquals(second, doc.previewRevision)
    }

    @Test
    fun `a graph document keeps the target of its path when created or reopened`() {
        for (target in ShaderTarget.entries) {
            val path = "assets/test/materials/example${target.extension}"
            val document = HollowIdeShaderGraphDocument(path, byteArrayOf())
            assertEquals(target, document.graph.target)
            assertEquals(document.graph, ShaderGraphFormat.read(document.encode().decodeToString(), path))
            val other = ShaderTarget.entries.first { it != target }
            assertFailsWith<IllegalArgumentException> { document.edit { ShaderNodeLibrary.default(other) } }
        }
    }

    @Test
    fun `saving or adding a missing function rebuilds transitive callers only and terminates on cycles`() {
        fun calling(vararg paths: String) = ShaderGraph(nodes = paths.mapIndexed { index, path ->
            ShaderGraphNode("call$index", ShaderNodeLibrary.FUNCTION_CALL, options = mapOf("path" to path))
        })
        val catalog = ShaderGraphCatalog(mapOf(
            "a.shaderfunc" to calling("missing.shaderfunc", "b.shaderfunc"),
            "b.shaderfunc" to calling("a.shaderfunc"),
            "use.material" to calling("b.shaderfunc"),
            "use.post" to calling("a.shaderfunc"),
            "other.material" to calling("unrelated.shaderfunc"),
        ))
        assertEquals(
            setOf("missing.shaderfunc", "a.shaderfunc", "b.shaderfunc", "use.material", "use.post"),
            catalog.affected(setOf("missing.shaderfunc")),
        )
    }

    @Test
    fun `a post pass can map UVs without a world and reconstruct positions only from projected depth`() {
        val requested = setOf(SOURCE, SCREEN_UV, SCENE_COLOR, SCENE_DEPTH, VIEW_DIRECTION, NODE_POSITION, FRAGMENT_DEPTH)
        assertEquals(setOf(SOURCE, SCREEN_UV), postInputs(requested, color = false, depth = false, projection = false))
        assertEquals(setOf(SOURCE, SCREEN_UV, SCENE_COLOR), postInputs(requested, color = true, depth = false))
        assertEquals(requested - FRAGMENT_DEPTH - NODE_POSITION, postInputs(requested, color = true, depth = true))
        assertEquals(requested - FRAGMENT_DEPTH, postInputs(requested, color = true, depth = true, node = true))
    }

    @Test
    fun `a post graph bound to the position of its world node cannot be a UI filter`() {
        val path = "test:effects/position.post"
        val graph = ShaderGraph(
            target = ShaderTarget.POST,
            nodes = listOf(
                ShaderGraphNode("node", "hollowengine:input/node_position"),
                ShaderGraphNode("out", ShaderNodeLibrary.POST_OUTPUT),
            ),
            links = listOf(ShaderGraphLink("node", "Position", "out", PostOutputs.COLOR)),
        )
        try {
            ShaderMaterials.changed(path, graph)
            assertTrue(VfxGraphMaterials.accepts(path, ShaderTarget.POST))
            assertFalse(ShaderMaterials.supportsUi(path))
            ShaderMaterials.changed(path, ShaderNodeLibrary.defaultPost())
            assertTrue(ShaderMaterials.supportsUi(path))
        } finally {
            ShaderMaterials.changed(path, null)
        }
    }

    @Test
    fun `particle templates reject model data before program construction`() {
        assertTrue(VfxGraphMaterials.accepts(ShaderGraphCompiler.compile(ShaderNodeLibrary.defaultSurface())))
        assertFalse(VfxGraphMaterials.accepts(ShaderGraphCompiler.compile(ShaderNodeLibrary.defaultPbr())))
    }
}
