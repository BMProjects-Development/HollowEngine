package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderStage.VERTEX
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage
import kotlin.test.*

class ShaderPipelineCreateEventTest {
    private val vertex = StageKey("gbuffers_entities", VERTEX)
    private val source = "#version 150 compatibility\nvoid main() { gl_Position = ftransform(); }"
    private val inputs = ShaderSources(mapOf(vertex to source))
    private val aliases = mapOf(vertex.program to vertex.program, "gbuffers_entities_translucent" to vertex.program)

    @Test
    fun `shared host sources get one instancing patch and keep distinct draw modes`() {
        val pipeline = ShaderPatches.pipeline(ShaderBackend.IRIS, inputs, aliases = aliases)
        assertTrue(pipeline.rejected.isEmpty(), pipeline.rejected.toString())
        val group = pipeline.groups.single()
        assertEquals(aliases.keys, group.values.mapTo(mutableSetOf()) { it.source })
        val plan = group.getValue(INSTANCED_OPAQUE).plan
        assertSame(plan, group.getValue(INSTANCED_TRANSLUCENT).plan)
        assertEquals(1, GlslStage.parse(plan.changes.getValue(vertex)).functions(INSTANCE_MODEL_VIEW).size)
        assertEquals(source, inputs[vertex])
    }

    @Test
    fun `a failed second link releases the first shader and leaves the next group usable`() {
        ShaderPipelineCreateEvent.register { event ->
            event.shaders["mod:copy"] = event.shaders[vertex.program]
        }.use {
            val pipeline = ShaderPatches.pipeline(ShaderBackend.IRIS, inputs, aliases = aliases)
            val released = mutableListOf<Int>()
            var id = 0
            val linked = pipeline.link(released::add) { variant ->
                check(variant.source != "gbuffers_entities_translucent")
                ++id
            }
            assertEquals(listOf(1), released)
            assertEquals(mapOf("mod:copy" to 2), linked)
        }
    }

    @Test
    fun `missing shadow operation rejects instancing without losing unrelated variants`() {
        val shadow = StageKey("shadow", VERTEX)
        val all = inputs.overlay(mapOf(shadow to "#version 150\nvoid main() { gl_Position = vec4(0.0); }"))
        val tint = shaderPatch("mod:tint") {
            program(vertex.program, VERTEX) { uniform("vec3", "tint") }
        }
        ShaderPipelineCreateEvent.register { event ->
            if (event.backend == ShaderBackend.IRIS) {
                event.shaders["mod:tinted"] = event.shaders[vertex.program].patch(tint)
                event.shaders["mod:missing"] = event.shaders["missing"].patch(tint)
            }
        }.use {
            val result = ShaderPatches.pipeline(ShaderBackend.IRIS, all, aliases = aliases + ("shadow_entities" to "shadow"))
            assertEquals(
                setOf(INSTANCED_OPAQUE, INSTANCED_TRANSLUCENT, INSTANCED_SHADOW, "mod:missing"),
                result.rejected.keys,
            )
            val plan = result.groups.single().getValue("mod:tinted").plan
            val stage = GlslStage.parse(plan.changes.getValue(vertex))
            assertTrue(stage.hasDeclaration("vec3", "tint"))
            assertTrue(stage.functions(INSTANCE_MODEL_VIEW).isEmpty())
        }
    }

    @Test
    fun `a failed listener or colliding group cannot erase or partially replace other variants`() {
        val first = ShaderPipelineCreateEvent.register { it.shaders["base"] = it.shaders[vertex.program] }
        val failed = ShaderPipelineCreateEvent.register {
            it.shaders["partial"] = it.shaders["base"]
            error("listener failed")
        }
        val last = ShaderPipelineCreateEvent.register {
            it.shaders.group {
                this["partialGroup"] = this["base"]
                this["base"] = this[vertex.program]
            }
            it.shaders["child"] = it.shaders["base"]
            it.shaders["independent"] = it.shaders[vertex.program]
        }
        val result = first.use { failed.use { last.use { ShaderPatches.pipeline(ShaderBackend.SODIUM, inputs) } } }
        assertEquals(listOf("base", "child", "independent"), result.groups.flatMap { it.keys })
        val compiled = mutableListOf<String>()
        val linked = result.link({}) {
            compiled.add(it.name)
            check(it.name != "base")
            it.name
        }
        assertEquals(listOf("base", "independent"), compiled)
        assertEquals(setOf("independent"), linked.keys)
    }

    @Test
    fun `variants use the accepted host extensions and bindings without replaying registration`() {
        val base = StageKey("surface", VERTEX)
        val original = ShaderSources(mapOf(base to "#version 150\nvoid main() { gl_Position = vec4(0.0); }"))
        val site = ShaderExtension<GlslStage>("surface:position")
        val binding = ShaderBinder { null }
        val variantBinding = ShaderBinder { null }
        var applications = 0
        val provider = shaderPatch("mod:provider", provides = setOf(site.id)) {
            applications++
            resource(binding)
            program(base.program, VERTEX) { uniform("float", "offset") }
            expose(site, base.program, VERTEX) { this }
        }
        val consumer = shaderPatch("mod:consumer", requires = setOf(site.id)) {
            applications++
            resource(variantBinding)
            extension(site).function("main").append("gl_Position.x += offset;")
        }
        val detail = shaderPatch("mod:alpha") {
            program(base.program, VERTEX) {
                require(function("main").references("offset").size == 1)
                uniform("vec4", "detail")
            }
        }
        val host = ShaderPatchPlanner(listOf(provider)).plan(ShaderBackend.IRIS, original)
        val sources = original.overlay(host.changes)
        ShaderPipelineCreateEvent.register { event ->
            if (event.packName == "test") {
                event.shaders["first"] = event.shaders["surface"].patch(consumer)
                event.shaders["second"] = event.shaders["first"].patch(detail)
            }
        }.use {
            val result = ShaderPatches.pipeline(ShaderBackend.IRIS, sources, "test", parents = mapOf(base.program to host))
            assertTrue(result.rejected.isEmpty(), result.rejected.toString())
            assertEquals(2, applications)
            val first = result.groups[0].getValue("first").plan
            val second = result.groups[1].getValue("second").plan
            assertEquals(setOf(binding, variantBinding), second.resources)
            assertEquals(setOf(binding, variantBinding), second.resourcesByProgram[base.program])
            assertEquals(setOf(binding), host.resourcesByProgram[base.program])
            assertFalse(GlslStage.parse(first.changes.getValue(base)).hasDeclaration("vec4", "detail"))
            val output = GlslStage.parse(second.changes.getValue(base))
            assertTrue(output.hasDeclaration("vec4", "detail"))
            assertTrue(output.hasDeclaration("float", "offset"))
            assertEquals(1, output.function("main").references("offset").size)
            val disabled = ShaderPatches.pipeline(ShaderBackend.IRIS, sources, "test", parents = mapOf(base.program to host), disabled = setOf(consumer.id))
            assertTrue(disabled.groups.isEmpty())
        }
        assertTrue(ShaderPatches.pipeline(ShaderBackend.IRIS, sources, "test", parents = mapOf(base.program to host)).groups.isEmpty())
    }
}
