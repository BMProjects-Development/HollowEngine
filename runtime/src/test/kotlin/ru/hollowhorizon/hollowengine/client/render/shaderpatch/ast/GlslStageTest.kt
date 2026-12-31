package ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GlslStageTest {
    @Test
    fun earlyDeclarationsPrecedeHostInitializersWhileModulesCanReadHostGlobals() {
        val stage = GlslStage.parse("#version 330\nconst float a=1.; const float b=a; void main() {}")
        stage.declare("const float replacement = 2.;", GlslPlacement.BEFORE_GLOBALS)
        stage.declare("float sampleB() { return b; }") { extension("GL_ARB_gpu_shader5", ExtensionBehavior.ENABLE) }
        stage.references("a").single().replace("replacement")
        val source = stage.print()
        val early = source.indexOf("const float replacement")
        val host = source.indexOf("const float b")
        assertTrue(source.indexOf("#extension") in 0 until early)
        assertTrue(early < host && host < source.indexOf("float sampleB"))
        assertEquals(1, GlslStage.parse(source).references("replacement").size)
    }

    @Test
    fun selectorsUseTheOriginalScopeAndSignature() {
        val stage = GlslStage.parse(
            """
            #version 330 compatibility
            uniform vec3 light;
            float shade(float x) { return x; }
            vec3 shade(in vec3 illumination) {
                vec3 diffuse = max(illumination, light);
                if (diffuse.x > 0.0) { float diffuse = light.x; }
                return diffuse;
            }
            void main() { gl_FragColor = vec4(shade(light), 1.0); }
            """.trimIndent(),
        )
        assertFailsWith<IllegalArgumentException> { stage.function("shade") }
        val shader = stage.function("shade", listOf("vec3"))
        val incoming = shader.parameterNames.single()
        val diffuse = shader.localInitializers("diffuse").single()
        val term = diffuse.call("max", arity = 2).arguments.first()
        assertEquals(incoming, term.referenceName)
        stage.declare("vec3 extra(vec3 v) { return v + light; }")
        term.replace("extra(${term.source})")
        assertTrue(stage.calls("extra").isEmpty())
        assertEquals(2, shader.references("light").size)

        val changed = GlslStage.parse(stage.print())
        val argument = changed.call("max").arguments.first()
        assertEquals(incoming, argument.call("extra").arguments.single().referenceName)
        assertEquals(1, changed.function("extra").references("light").size)
    }

    @Test
    fun insertedStatementsStayInTheUnbracedBranch() {
        val stage = GlslStage.parse("void main(){ if(enabled) runEffect(); else skipEffect(); }")
        val run = stage.call("runEffect")
        run.before("first(); second();")
        run.after("third();")
        run.after("fourth();")
        val main = stage.function("main")
        main.prepend("setup();")
        main.append("cleanup();")
        val result = stage.print()
        assertEquals(result, stage.print())
        assertFailsWith<IllegalStateException> { main.append("late();") }
        val calls = GlslStage.parse(result).function("main").calls()
        assertEquals(
            listOf("setup", "first", "second", "runEffect", "third", "fourth", "skipEffect", "cleanup"),
            calls.map { it.name },
        )
    }

    @Test
    fun replacingReferencesPreservesMembersAndAssociativity() {
        val stage = GlslStage.parse(
            """
            struct Data { float value; };
            uniform Data data;
            uniform float value;
            float compute() { return data.value - value; }
            """.trimIndent(),
        )
        assertEquals(1, stage.replaceReferences("value", "value - adjust()"))
        val result = stage.print()
        assertTrue("data.value - (value - adjust())" in result)
        assertEquals(1, GlslStage.parse(result).calls("adjust").size)
    }

    @Test
    fun noOpPreservesOriginalCommentsAndPreprocessorMetadata() {
        val source = "#version 120\n/* DRAWBUFFERS:02 */\nvoid main(void) { }"
        assertEquals(source, GlslStage.parse(source).print())
    }

    @Test
    fun modulePreprocessingInheritsProfileAndInsertsExtensionsBeforeDeclarations() {
        val stage = GlslStage.parse("#version 330 compatibility\nuniform vec3 tint; void main() {}")
        stage.declare {
            define("LIGHTS", "2")
            extension("GL_ARB_gpu_shader5", ExtensionBehavior.REQUIRE)
            module("lights", """
                #if __VERSION__ == 330 && defined(GL_compatibility_profile)
                uniform vec3 lamps[LIGHTS];
                vec3 lighting() { return tint * lamps[0]; }
                #else
                #error wrong host profile
                #endif
            """.trimIndent())
            include("lights")
        }
        assertFailsWith<IllegalArgumentException> { stage.declare { extension("GL_ARB_gpu_shader5", ExtensionBehavior.DISABLE) } }
        val source = stage.print()
        assertTrue(source.indexOf("#extension GL_ARB_gpu_shader5") in 0 until source.indexOf("uniform vec3 tint"))
        assertTrue("lamps[2]" in source)
        assertEquals(1, GlslStage.parse(source).function("lighting").references("tint").size)
    }

    @Test
    fun moduleChecksEveryGlobalBeforeAddingAny() {
        val stage = GlslStage.parse("uniform vec3 first, second;\nvoid main() { }")
        assertTrue(stage.hasDeclaration("vec3", "second"))
        assertFalse(stage.hasDeclaration("float", "second"))
        assertFailsWith<IllegalArgumentException> { stage.declare("float visible; float second;") }
        stage.uniform("float", "visible", 3)
        assertFailsWith<IllegalArgumentException> { stage.uniform("float", "visible") }
        assertFailsWith<IllegalArgumentException> { stage.uniform("int", "bad", 0) }
        assertFailsWith<IllegalArgumentException> { stage.declare("void main() {}") }
        assertTrue("visible[3]" in stage.print())
    }

    @Test
    fun conflictsAndInvalidInputAreRejectedBeforePrinting() {
        val stage = GlslStage.parse("void main() { x = shade(tint(value)); }")
        val tint = stage.call("tint")
        assertFails { tint.replace("value); other(") }
        tint.replace("value")
        assertFailsWith<IllegalArgumentException> { stage.call("shade").replace("1.0") }
        assertFailsWith<IllegalArgumentException> { tint.replace("other()") }
        assertFails { GlslStage.parse("#ifdef LIGHT\nvoid main() { }\n#endif") }
        assertFails { GlslStage.parse("void main( { }") }
    }
}
