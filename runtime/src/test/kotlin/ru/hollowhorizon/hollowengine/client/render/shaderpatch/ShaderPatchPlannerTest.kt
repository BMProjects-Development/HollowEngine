package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderStage.FRAGMENT
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderStage.VERTEX
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslCall
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslFunction
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage
import kotlin.test.*

class ShaderPatchPlannerTest {
    private val vertex = StageKey("entities", VERTEX)
    private val fragment = StageKey("entities", FRAGMENT)
    private val inputs = ShaderSources(
        mapOf(
            vertex to "#version 150\nvoid main() { gl_Position = vec4(0.0); }",
            fragment to "#version 150\nout vec4 color; void main() { color = vec4(sin(0.3)); }",
        ),
        setOf("composite3"),
    )

    @Test
    fun `a failed preferred program relinks its dependencies from the original source without another event`() {
        fun provider(id: String, supersedes: Set<String>) = shaderPatch(id, provides = setOf("surface"), supersedes = supersedes) {
            program("entities", FRAGMENT) { function("main").call("sin").replace("$id()") }
        }
        val consumer = shaderPatch("consumer", requires = setOf("surface")) {
            program("entities", VERTEX) { function("main").append("gl_Position.y += 0.1;") }
        }
        var registrations = 0
        val tried = mutableListOf<List<String>>()
        ShaderProgramCreateEvent.register { event ->
            registrations++
            event.patch(provider("generic", emptySet()))
            event.patch(provider("specialized", setOf("generic")))
            event.patch(consumer)
        }.use {
            val linked = ShaderPatches.activate(ShaderBackend.IRIS, inputs) { plan ->
                tried += plan.applied
                if ("specialized" in plan.applied) error("Driver rejected shader")
                plan.changes.getValue(fragment)
            }
            assertContains(assertNotNull(linked), "generic()")
            assertFalse("specialized" in linked)
        }
        assertEquals(1, registrations)
        assertEquals(listOf(listOf("specialized", "consumer"), listOf("generic", "consumer")), tried)
    }

    @Test
    fun `a program event can contribute a universal and a pack specific patch only for its subscription`() {
        val common = shaderPatch("common") {
            program("entities", VERTEX) { uniform("float", "offset") }
        }
        val fork = shaderPatch("fork", ShaderBackend.IRIS, requires = setOf("common")) {
            program("entities", FRAGMENT) { function("main").call("sin").replace("1.0") }
        }
        ShaderProgramCreateEvent.register { event ->
            if ("entities" in event.programs) event.patch(common)
            if (event.packName == "fork") event.patch(fork)
        }.use {
            val known = ShaderPatches.plan(ShaderBackend.IRIS, inputs, "fork")
            assertEquals(listOf("common", "fork"), known.applied)
            assertEquals(setOf(vertex, fragment), known.changes.keys)
            val other = ShaderPatches.plan(ShaderBackend.IRIS, inputs, "other")
            assertEquals(listOf("common"), other.applied)
            assertEquals(setOf(vertex), other.changes.keys)
        }
        assertTrue(ShaderPatches.plan(ShaderBackend.IRIS, inputs, "fork").changes.isEmpty())
    }

    @Test
    fun `failed host links cannot silently drop required features`() {
        val basic = shaderPatch("basic", provides = setOf("light")) {
            program("entities", VERTEX) { uniform("float", "light") }
        }
        val advanced = shaderPatch("advanced", provides = setOf("light", "fog"), supersedes = setOf("basic")) {
            program("entities", VERTEX) { uniform("float", "fog") }
        }
        val plans = ShaderPatchPlanner(listOf(advanced, basic)).alternatives(ShaderBackend.IRIS, inputs, emptyMap(), emptySet())
        assertEquals(listOf("advanced"), plans.single().applied)
        val complete = shaderPatch("complete", provides = setOf("light", "fog")) {
            program("entities", VERTEX) { uniform("float", "replacement") }
        }
        val partial = shaderPatch("partial", provides = setOf("light"), supersedes = setOf("complete")) {
            program("entities", VERTEX) { uniform("float", "light") }
        }
        val preferred = shaderPatch("preferred", provides = setOf("light", "fog"), supersedes = setOf("partial", "complete")) {
            program("entities", VERTEX) { uniform("float", "first") }
        }
        val planner = ShaderPatchPlanner(listOf(preferred, partial, complete))
        val attempts = planner.alternatives(ShaderBackend.IRIS, inputs, emptyMap(), emptySet())
        assertEquals(listOf("preferred", "complete"), attempts.map { it.applied.single() }.toList())
    }

    @Test
    fun `a faulty registration or duplicate leaves other subscribers and the first patch intact`() {
        fun patch(id: String, name: String) = shaderPatch(id) { stage("entities", VERTEX).uniform("float", name) }
        val first = ShaderProgramCreateEvent.register { it.patch(patch("first", "original")) }
        val failed = ShaderProgramCreateEvent.register {
            it.patch(patch("failed", "partial"))
            error("incomplete registration")
        }
        val last = ShaderProgramCreateEvent.register {
            it.patch(patch("first", "duplicate"))
            it.patch(patch("last", "extra"))
        }
        val result = first.use { failed.use { last.use { ShaderPatches.plan(ShaderBackend.SODIUM, inputs) } } }
        assertEquals(listOf("first", "last"), result.applied)
        assertEquals(2, result.rejected.size)
        assertTrue(GlslStage.parse(result.changes.getValue(vertex)).hasDeclaration("float", "original"))
    }

    @Test
    fun `missing last operation discards every stage resource and dependent while preserving unrelated patches`() {
        val bad = shaderPatch("material", provides = setOf("color")) {
            resource(ShaderBinder { error("must not be bound") })
            program("entities", VERTEX) { uniform("float", "offset") }
            program("entities", FRAGMENT) { function("main").call("missing").replace("1.0") }
        }
        val consumer = shaderPatch("bloom", requires = setOf("color")) {
            program("entities", FRAGMENT) { uniform("vec3", "gain") }
        }
        val geometry = shaderPatch("geometry") { program("entities", VERTEX) { uniform("mat4", "pose") } }
        val result = ShaderPatchPlanner(listOf(consumer, geometry, bad)).plan(ShaderBackend.IRIS, inputs)
        assertEquals(setOf("material", "bloom"), result.rejected.keys)
        assertEquals(listOf("geometry"), result.applied)
        assertTrue(result.resources.isEmpty())
        assertEquals(setOf(vertex), result.changes.keys)
        with(GlslStage.parse(result.changes.getValue(vertex))) {
            assertTrue(hasDeclaration("mat4", "pose"))
            assertFalse(hasDeclaration("float", "offset"))
        }
    }

    @Test
    fun `shadow variants do not inherit resources attached to a different physical program`() {
        val shadow = StageKey("shadow", VERTEX)
        val all = inputs.overlay(mapOf(shadow to inputs[vertex]))
        val light = ShaderBinder { null }
        val geometry = ShaderBinder { null }
        val host = shaderPatch("light") {
            resource(light)
            expose(ShaderExtension<GlslStage>("light"), "entities", FRAGMENT) { this }
        }
        val variant = shaderPatch("geometry") {
            resource(geometry)
            for (name in programs) stage(name, VERTEX).uniform("mat4", "pose")
        }
        val parent = ShaderPatchPlanner(listOf(host)).plan(ShaderBackend.IRIS, all)
        val plan = ShaderPatchPlanner(listOf(variant)).plan(ShaderBackend.IRIS, all, parent = parent)
        assertEquals(setOf(light, geometry), plan.resourcesByProgram[vertex.program])
        assertEquals(setOf(geometry), plan.resourcesByProgram[shadow.program])
    }

    @Test
    fun `extension points resolve against the latest stage and independent insertions compose`() {
        val point = ShaderExtension<GlslCall>("color")
        val provider = shaderPatch("surface", provides = setOf(point.id)) {
            expose(point, "entities", FRAGMENT) { function("main").call("sin") }
        }
        val first = shaderPatch("first", requires = setOf(point.id)) {
            extension(point).before("float brightness = 0.1;")
        }
        val second = shaderPatch("second", requires = setOf(point.id)) {
            extension(point).after("color.a = 0.5;")
        }
        val result = ShaderPatchPlanner(listOf(second, provider, first)).plan(ShaderBackend.IRIS, inputs)
        assertEquals(listOf("surface", "first", "second"), result.applied)
        val main = GlslStage.parse(result.changes.getValue(fragment)).function("main")
        assertEquals(1, main.localInitializers("brightness").size)
        assertEquals(2, main.references("color").size)
    }

    @Test
    fun `a provider can expose its new declarations through another provider and rolls back unresolved exports`() {
        val hook = ShaderExtension<GlslFunction>("hook")
        val bridge = ShaderExtension<GlslFunction>("bridge")
        val provider = shaderPatch("surface", provides = setOf(hook.id)) {
            stage("entities", FRAGMENT).declare("void hook() {}")
            expose(hook, "entities", FRAGMENT) { function("hook") }
        }
        val forward = shaderPatch("forward", requires = setOf(hook.id), provides = setOf(bridge.id)) {
            expose(bridge) { extension(hook) }
        }
        val consumer = shaderPatch("consumer", requires = setOf(bridge.id)) {
            extension(bridge).append("float shade = 0.1;")
        }
        val invalid = shaderPatch("invalid") {
            stage("entities", VERTEX).declare("float partial;")
            expose(ShaderExtension<GlslFunction>("invalid"), "entities", VERTEX) { function("missing") }
        }
        val result = ShaderPatchPlanner(listOf(consumer, provider, forward, invalid)).plan(ShaderBackend.IRIS, inputs)
        assertEquals(listOf("surface", "forward", "consumer"), result.applied, result.rejected.toString())
        assertEquals(setOf(fragment), result.changes.keys)
        assertEquals(1, GlslStage.parse(result.changes.getValue(fragment)).function("hook").localInitializers("shade").size)
    }

    @Test
    fun `provider selection waits for competing prerequisites and falls back on a failed alternative`() {
        val base = shaderPatch("base", provides = setOf("surface")) { stage("entities", FRAGMENT) }
        val setup = shaderPatch("setup") { stage("entities", FRAGMENT).uniform("float", "gain") }
        fun plan(supersedes: Set<String> = emptySet(), pin: Boolean = false, valid: Boolean = true): ShaderPatchPlan {
            val fork = shaderPatch("fork", provides = setOf("surface"), requires = setOf("setup"), supersedes = supersedes) {
                require(valid && stage("entities", FRAGMENT).hasDeclaration("float", "gain"))
            }
            val selections = if (pin) mapOf("surface" to "fork") else emptyMap()
            return ShaderPatchPlanner(listOf(base, fork, setup)).plan(ShaderBackend.IRIS, inputs, selections)
        }
        assertEquals(setOf("base", "fork"), plan().rejected.keys)
        assertEquals(listOf("setup", "fork"), plan(pin = true).applied)
        assertEquals(listOf("setup", "fork"), plan(setOf("base")).applied)
        assertEquals(listOf("setup", "base"), plan(pin = true, valid = false).applied)
    }

    @Test
    fun `a selected provider can use a default when the competing specialization needs its output`() {
        val surface = shaderPatch("surface") { stage("entities", FRAGMENT) }
        val base = shaderPatch("base") { stage("entities", VERTEX) }
        val chosen = shaderPatch("chosen", provides = setOf("surface"), requires = setOf("base")) {
            stage("entities", FRAGMENT)
        }
        val other = shaderPatch("other", provides = setOf("base"), requires = setOf("surface")) {
            stage("entities", VERTEX)
        }
        val planner = ShaderPatchPlanner(listOf(surface, base, chosen, other))
        val result = planner.plan(ShaderBackend.IRIS, inputs, selections = mapOf("surface" to "chosen"))
        assertEquals(listOf("base", "chosen"), result.applied)
    }

    @Test
    fun `ambiguous providers cannot silently override each other or bypass validation`() {
        fun candidate(id: String) = shaderPatch(id, provides = setOf("surface")) {
            program("entities", FRAGMENT) { uniform("float", id) }
        }
        val planner = ShaderPatchPlanner(listOf(candidate("a"), candidate("b")))
        val conflict = planner.plan(ShaderBackend.IRIS, inputs)
        assertEquals(setOf("a", "b"), conflict.rejected.keys)
        assertTrue(conflict.changes.isEmpty())
        val pinned = planner.plan(ShaderBackend.IRIS, inputs, selections = mapOf("surface" to "b"))
        assertEquals(listOf("b"), pinned.applied)
        val disabled = planner.plan(ShaderBackend.IRIS, inputs, disabled = setOf("surface"))
        assertTrue(disabled.applied.isEmpty())
    }

    @Test
    fun `a new pass occupies a free slot atomically and later edits preserve its render targets`() {
        val pass = shaderPatch("pass") {
            pass("composite3", inputs[vertex], "#version 150\n/* RENDERTARGETS: 0,3 */\nout vec4 c; void main(){ c=vec4(1.0); }")
        }
        val consumer = shaderPatch("use", requires = setOf("pass")) {
            program("composite3", FRAGMENT) { function("main").append("c *= 0.5;") }
        }
        val result = ShaderPatchPlanner(listOf(consumer, pass)).plan(ShaderBackend.IRIS, inputs)
        assertEquals(listOf("pass", "use"), result.applied, result.rejected.toString())
        assertEquals(2, result.changes.size)
        assertContains(result.changes.getValue(StageKey("composite3", FRAGMENT)), "RENDERTARGETS: 0,3")
        val noSlot = ShaderSources(mapOf(vertex to inputs[vertex]))
        assertTrue(ShaderPatchPlanner(listOf(pass)).plan(ShaderBackend.IRIS, noSlot).changes.isEmpty())
    }

    @Test
    fun `cyclic and missing dependencies do not block optional ordering constraints`() {
        val patches = listOf(
            shaderPatch("a", requires = setOf("b")) { stage("entities", VERTEX) },
            shaderPatch("b", requires = setOf("a")) { stage("entities", FRAGMENT) },
            shaderPatch("c", requires = setOf("missing")) { stage("entities", VERTEX) },
            shaderPatch("d", after = setOf("a", "c")) { stage("entities", VERTEX) },
        )
        val result = ShaderPatchPlanner(patches).plan(ShaderBackend.IRIS, inputs)
        assertEquals(3, result.rejected.size)
        assertEquals(listOf("d"), result.applied)
    }
}
