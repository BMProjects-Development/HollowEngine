package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr.FRAME_FUNCTION
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr.FRAME_UNIFORM
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr.materialModule
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderInput as Input
import ru.hollowhorizon.hollowengine.fabric.internal.rendering.irisInstancing
import kotlin.test.*

class MaterialUvTest {
    private val vertex = StageKey("host", ShaderStage.VERTEX)
    private val fragment = StageKey("host", ShaderStage.FRAGMENT)

    private val graph = ShaderGraph(
        nodes = listOf(
            ShaderGraphNode("uv", "hollowengine:input/uv"),
            ShaderGraphNode("texture", "hollowengine:input/texture_uv"),
            ShaderGraphNode("difference", "hollowengine:math/subtract"),
            ShaderGraphNode("sample", "hollowengine:texture/sample", options = mapOf("flip_x" to "true")),
            ShaderGraphNode("unlit", ShaderNodeLibrary.UNLIT),
            ShaderGraphNode("out", ShaderNodeLibrary.MATERIAL_OUTPUT),
        ),
        links = listOf(
            ShaderGraphLink("uv", "UV", "difference", "A"),
            ShaderGraphLink("texture", "UV", "difference", "B"),
            ShaderGraphLink("difference", "Out", "unlit", "BaseColor"),
            ShaderGraphLink("sample", "A", "unlit", "Alpha"),
            ShaderGraphLink("unlit", "BSDF", "out", "Surface"),
        ),
    )

    @Test
    fun atlasRemapsSamplesButKeepsLocalCoordinatesOnBothBackends() {
        val code = ShaderGraphCompiler.compile(graph, linearColor = true)
        assertTrue(code.diagnostics.isEmpty(), code.diagnostics.toString())
        assertTrue(code.inputs.containsAll(setOf(Input.UV, Input.TEXTURE_UV, Input.FRAME_UV)))
        val material = shaderPatch("test:material") { materialModule("host", code) }
        for (backend in listOf(ShaderBackend.VANILLA, ShaderBackend.IRIS)) {
            val iris = backend == ShaderBackend.IRIS
            val vs = if (iris) """
                #version 330 compatibility
                out vec2 tex;
                void main() {
                    tex = gl_MultiTexCoord0.xy;
                    gl_Position = ftransform();
                }
            """ else """
                #version 150
                in vec2 UV0;
                in ivec2 UV1;
                in ivec2 UV2;
                uniform mat4 ModelViewMat;
                uniform mat3 NormalMat;
                out vec2 tex;
                void main() {
                    tex = UV0;
                    gl_Position = ModelViewMat * vec4(NormalMat * vec3(UV1, UV2.x), 1.0);
                }
            """
            val sources = ShaderSources(mapOf(vertex to vs.trimIndent(),
                fragment to "#version 150\nvoid main() {}"))
            val single = ShaderPatchPlanner(listOf(material)).plan(backend, sources)
            assertTrue(single.rejected.isEmpty(), single.rejected.toString())
            val fs = GlslStage.parse(single.changes.getValue(fragment))
            val evaluate = fs.function("he_EvaluateMaterial")
            assertTrue(evaluate.references("he_SurfaceUV").isNotEmpty())
            assertTrue(evaluate.references("sg_texture_uv").isNotEmpty())
            assertTrue(evaluate.calls("sg_frame_uv").isNotEmpty())
            assertTrue(fs.function("sg_frame_uv").references("he_SurfaceFrame").isNotEmpty())
            val stage = GlslStage.parse(single.changes.getValue(vertex))
            assertTrue(stage.function(FRAME_FUNCTION).references(FRAME_UNIFORM).isNotEmpty())
            val patch = if (iris) irisInstancing else vanillaInstancing
            val batch = ShaderPatchPlanner(listOf(patch)).plan(backend, sources.overlay(single.changes))
            assertTrue(batch.rejected.isEmpty(), batch.rejected.toString())
            val linked = GlslStage.parse(batch.changes.getValue(vertex))
            val raw = linked.function("main").assignmentValues("he_SurfaceUV").single()
            assertTrue(raw.references("UV0").isNotEmpty())
            assertTrue(raw.calls("sg_frame_uv").isEmpty())
            assertTrue(raw.calls("_he_InstanceUV").isEmpty())
            assertEquals(1, linked.function(FRAME_FUNCTION).calls("_he_InstanceWindow").size)
        }
    }
}
