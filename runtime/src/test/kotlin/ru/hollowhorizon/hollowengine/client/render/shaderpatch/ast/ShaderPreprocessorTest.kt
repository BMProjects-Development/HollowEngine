package ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShaderPreprocessorTest {
    @Test
    fun newPackProgramsKeepOrderedTargetsAndDropLineDirectivesAcrossEdits() {
        val source = ShaderPreprocessor.expand(
            """
            #version 120
            /* DRAWBUFFERS:02 */
            #line 7 3 // imported code
            /* RENDERTARGETS: 0,7,10 */
            void main(void) { writeTargets(); }
            """.trimIndent(),
            preserveLineDirectives = false,
        )
        assertFalse("#line" in source)
        val stage = GlslStage.parse(source, preserveLineDirectives = false)
        stage.function("main", emptyList()).call("writeTargets").before("prepare();")
        val output = stage.print()
        val first = output.indexOf("/* DRAWBUFFERS:02 */")
        val second = output.indexOf("/* RENDERTARGETS: 0,7,10 */")
        assertTrue(first in 0 until second)
        assertEquals(1, GlslStage.parse(output).calls("prepare").size)
    }

    @Test
    fun onlyActiveBranchesContributeDirectivesAndCalls() {
        val result = ShaderPreprocessor.expand(
            """
            /* #version 120 */
            # version 330 compatibility
            #define SAMPLE(v) shade(v)
            #if __VERSION__ >= 330 && defined(GL_compatibility_profile)
            #extension GL_ARB_gpu_shader5 : enable
            #line 123 7
            void main() { SAMPLE(eye); }
            #else
            #extension GL_FAKE_disabled : enable
            #error inactive
            #include "unavailable"
            #endif
            """.trimIndent(),
        )
        assertTrue(result.startsWith("#version 330 compatibility"))
        assertTrue("#extension GL_ARB_gpu_shader5" in result)
        assertFalse("GL_FAKE_disabled" in result)
        val stage = GlslStage.parse(result)
        assertEquals("eye", stage.call("shade").arguments.single().referenceName)
        stage.uniform("vec3", "eye")
        assertTrue("#line 123 7" in stage.print())
    }

    @Test
    fun modulesShareMacrosAndResolveQuotedIncludesRelativeToTheirOwner() {
        val result = ShaderPreprocessor.expand(
            """
            #version 150
            #define APPLY(x) transform(x)
            #include <lights/shade.glsl>
            // #include "/system"
            void main() { shade(); }
            """.trimIndent(),
            mapOf(
                "lights/shade.glsl" to "#include \"./helpers.glsl\"\nvoid shade() { APPLY(light); }",
                "lights/helpers.glsl" to "void transform(vec3 light) {}",
                "helpers.glsl" to "#error wrong include root",
            ),
        )
        val stage = GlslStage.parse(result)
        assertEquals("light", stage.function("shade").call("transform").arguments.single().referenceName)
        assertEquals(listOf("vec3"), stage.function("transform").parameterTypes)
    }

    @Test
    fun injectedIncludesFollowVersionAndUseTheSamePreprocessor() {
        val result = ShaderPreprocessor.expand("#version 330 core\nvoid main() { computeLight(); }") {
            define("FEATURE_LIGHTS")
            module("lights", "#ifdef FEATURE_LIGHTS\nvoid computeLight() { emitLight(); }\n#endif")
            extension("GL_ARB_gpu_shader5", ExtensionBehavior.ENABLE)
            include("lights")
        }
        assertTrue(result.startsWith("#version 330 core\n#extension GL_ARB_gpu_shader5 : enable"))
        assertEquals(1, GlslStage.parse(result).function("computeLight").calls("emitLight").size)
    }

    @Test
    fun rejectsCyclesMissingModulesAndUnbalancedConditionals() {
        val cycle = assertFailsWith<IllegalArgumentException> {
            ShaderPreprocessor.expand(
                "#include \"a\"",
                mapOf("a" to "#include \"b\"", "b" to "#include \"./a\""),
            )
        }
        assertTrue("a -> b -> a" in cycle.message.orEmpty())
        assertFailsWith<IllegalArgumentException> { ShaderPreprocessor.expand("#include \"build.gradle.kts\"") }
        assertFailsWith<IllegalArgumentException> { ShaderPreprocessor.expand("#include \"../other\"") }
        assertFailsWith<IllegalArgumentException> { ShaderPreprocessor.expand("#error required GLSL feature missing") }
        assertFailsWith<IllegalArgumentException> { ShaderPreprocessor.expand("#if 0\nvoid ignored() {}") }
        assertFailsWith<IllegalArgumentException> { ShaderPreprocessor.expand("#endif") }
    }
}
