package ru.hollowhorizon.hollowengine.client.shadergraph

import org.junit.jupiter.api.io.TempDir
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ModelPass
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderBackend
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderPatches
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderPipelineCreateEvent
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderSources
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderStage
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.StageKey
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.shaderPatch
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxGraphMaterials
import ru.hollowhorizon.hollowengine.common.files.EngineAssets
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.*

class MaterialRegistrationTest {
    @Test
    fun `a shading node can provide a preview and specialize an unrelated host without PBR`() {
        val id = "addon:paint"
        val paint = shaderNode(id, ShaderNodeCategory.SHADING) {
            shading(SurfaceShading(listOf(SurfaceField("Coverage", ShaderType.FLOAT, 0.75f)), linear = false) { value ->
                "vec4(${value("Coverage", "0.0")})"
            })
        }
        val graph = ShaderGraph(
            nodes = listOf(ShaderGraphNode("paint", id), ShaderGraphNode("out", ShaderNodeLibrary.MATERIAL_OUTPUT)),
            links = listOf(ShaderGraphLink("paint", "BSDF", "out", "Surface")),
        )
        val host = "addon"
        val vs = StageKey(host, ShaderStage.VERTEX)
        val fs = StageKey(host, ShaderStage.FRAGMENT)
        val sources = ShaderSources(mapOf(
            vs to "#version 150\nvoid main() { gl_Position = vec4(1.0); }",
            fs to "#version 150\nout vec4 color; void main() {}",
        ))
        val instance = shaderPatch("addon:instances") {
            program(host, ShaderStage.VERTEX) { function("main").append("gl_Position.x += float(gl_InstanceID);") }
        }
        ShaderNodeTypes.register(paint).use {
            val compiled = ShaderGraphCompiler.compile(graph)
            assertTrue(compiled.diagnostics.isEmpty(), compiled.diagnostics.toString())
            assertFalse(VfxGraphMaterials.accepts(compiled))
            assertEquals(setOf("Coverage", SurfaceOutputs.VERTEX_OFFSET), compiled.outputs.keys)
            val preview = ShaderGraphCompiler.compilePreview(graph)
            assertTrue(preview.diagnostics.isEmpty())
            assertFalse("HeSurface" in ShaderGraphTemplates.preview(preview))
            ShaderPipelineCreateEvent.register { event ->
                event.shaders.material(id, mapOf(ModelPass.OPAQUE to host), instance) { name, code, _ ->
                    val coverage = code.outputs.getValue("Coverage")
                    program(name, ShaderStage.FRAGMENT) { function("main").append("color = vec4($coverage);") }
                }
            }.use {
                val materials = assertNotNull(ShaderPatches.pipeline(ShaderBackend.VANILLA, sources).materials)
                val result = assertNotNull(materials.plan("addon:test.material", graph))
                assertTrue(result.rejected.isEmpty(), result.rejected.toString())
                val instanced = result.groups.last().values.single().plan
                val fragment = GlslStage.parse(instanced.changes.getValue(fs))
                assertEquals(1, fragment.function("main").assignmentValues("color").size)
                assertFalse(fragment.hasDeclaration("sampler2D", "sg_normalMap"))
                assertEquals(1, GlslStage.parse(instanced.changes.getValue(vs)).references("gl_InstanceID").size)
            }
        }
    }

    @Test
    fun `the same adapter must validate both passes and ambiguous candidates are rejected`() {
        val passes = mapOf(ModelPass.OPAQUE to "base", ModelPass.SHADOW to "shadow")
        val sources = ShaderSources(buildMap {
            for (name in passes.values) {
                put(StageKey(name, ShaderStage.VERTEX), "#version 150\nvoid main() { gl_Position = vec4(1.0); }")
                put(StageKey(name, ShaderStage.FRAGMENT), "#version 150\nvoid main() { decode(); }")
            }
        })
        val instancing = shaderPatch("test:instances") {
            for (name in programs) program(name, ShaderStage.VERTEX) { function("main").append("gl_Position.x += float(gl_InstanceID);") }
        }
        fun candidate(id: String, allowed: Set<ModelPass>) = ShaderPipelineCreateEvent.register { event ->
            event.shaders.material(ShaderNodeLibrary.UNLIT, passes, instancing, id = id, accepts = { "decode" in it }) { name, _, pass ->
                require(pass in allowed)
                program(name, ShaderStage.FRAGMENT) { function("main").append("$id();") }
            }
        }
        fun plan() = assertNotNull(ShaderPatches.pipeline(ShaderBackend.VANILLA, sources).materials)
            .plan("test:layer.material", ShaderNodeLibrary.defaultSurface())

        candidate("broken", setOf(ModelPass.OPAQUE)).use {
            assertNull(plan())
            candidate("whole", passes.keys).use {
                val group = assertNotNull(plan()).groups.first()
                assertEquals(2, group.size)
                for (variant in group.values) {
                    val body = GlslStage.parse(variant.plan.changes.getValue(StageKey(variant.source, ShaderStage.FRAGMENT)))
                    assertEquals(1, body.function("main").calls("whole").size)
                    assertTrue(body.function("main").calls("broken").isEmpty())
                }
                candidate("ambiguous", passes.keys).use { assertNull(plan()) }
            }
        }
    }

    @Test
    fun `linking decides between adapters and releases losing programs without mixing passes`() {
        val hosts = mapOf(ModelPass.OPAQUE to "base", ModelPass.SHADOW to "shadow")
        val sources = ShaderSources(buildMap {
            for (host in hosts.values) {
                put(StageKey(host, ShaderStage.VERTEX), "#version 150\nvoid main() { gl_Position = vec4(1.0); }")
                put(StageKey(host, ShaderStage.FRAGMENT), "#version 150\nvoid main() {}")
            }
        })
        val shading = ShaderNodeLibrary.UNLIT
        val instancing = shaderPatch("test:instances") {
            for (name in programs) program(name, ShaderStage.VERTEX) { function("main").append("gl_Position.x += float(gl_InstanceID);") }
        }
        val released = mutableListOf<String>()
        val attempted = mutableListOf<String>()
        ShaderPipelineCreateEvent.register { event ->
            for (id in listOf("basic", "fork")) event.shaders.material(shading, hosts, instancing, id = id) { name, _, _ ->
                program(name, ShaderStage.FRAGMENT) { function("main").append("$id();") }
            }
        }.use {
            fun link(preferred: String? = null, reject: String? = null): Collection<String> {
                released.clear()
                attempted.clear()
                val selection = if (preferred == null) emptyMap() else mapOf(shading to preferred)
                val pipeline = ShaderPatches.pipeline(ShaderBackend.VANILLA, sources, selections = selection)
                return assertNotNull(pipeline.materials).link("test:model.material", ShaderNodeLibrary.defaultSurface(), released::add) { variant ->
                    val fragment = variant.plan.changes.getValue(StageKey(variant.source, ShaderStage.FRAGMENT))
                    val id = if ("fork()" in fragment) "fork" else "basic"
                    val mode = if ("/instanced/" in variant.name) "batch" else "single"
                    val handle = "$id:$mode:${variant.source}"
                    attempted += handle
                    if (reject == handle) error("Could not link shadow")
                    handle
                }.values
            }
            val fallback = link("fork", "fork:single:shadow")
            assertEquals(4, fallback.size)
            assertTrue(fallback.all { it.startsWith("basic:") })
            assertEquals(listOf("fork:single:base"), released)
            assertEquals(4, link(reject = "fork:single:shadow").size)
            assertEquals(listOf("fork:single:base"), released)
            assertTrue(link().isEmpty())
            assertEquals(8, released.size)
            assertEquals(attempted.sorted(), released.sorted())
            assertEquals(2, link("fork", "fork:batch:shadow").size)
            assertEquals(listOf("fork:batch:base"), released)
            assertTrue(attempted.none { it.startsWith("basic:") })
        }
    }

    @Test
    fun `a new resource layer replaces shader modules and templates on the next build`(@TempDir root: Path) {
        val code = ShaderGraphCompiler.compilePreview(ShaderNodeLibrary.defaultPbr())
        val original = ShaderGraphTemplates.preview(code)
        val shaders = root.resolve("assets/hollowengine/shaders")
        val brdf = shaders.resolve("lighting").createDirectories().resolve("bsdf.glsl")
        val fragment = shaders.resolve("graph").createDirectories().resolve("preview.fsh")
        EngineAssets.overrideProjectRoot(root).use {
            brdf.writeText("float packLighting = 1.0;")
            fragment.writeText("float packPreview = 0.1;\n//#functions")
            val replaced = ShaderGraphTemplates.preview(code)
            assertTrue("packLighting" in replaced && "packPreview" in replaced)
        }
        assertEquals(original, ShaderGraphTemplates.preview(code))
    }
}
