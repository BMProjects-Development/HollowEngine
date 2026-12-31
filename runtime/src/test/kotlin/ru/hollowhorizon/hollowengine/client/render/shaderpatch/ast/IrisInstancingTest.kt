package ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast

import io.github.douira.glsl_transformer.GLSLLexer
import io.github.douira.glsl_transformer.ast.transform.JobParameters
import io.github.douira.glsl_transformer.token_filter.ChannelFilter
import io.github.douira.glsl_transformer.token_filter.TokenChannel
import org.antlr.v4.runtime.CharStreams
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.*
import ru.hollowhorizon.hollowengine.fabric.internal.rendering.irisInstancing
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class IrisInstancingTest {
    @Test
    fun outputForIrisLeavesNoPreprocessorTokensForTheHost() {
        val output = patch("#version 120\n#line 7 1\nvoid main() {\n#line 12\ngl_Position = ftransform();\n}")
        val filter = ChannelFilter<JobParameters>(TokenChannel.PREPROCESSOR)
        assertTrue(GLSLLexer(CharStreams.fromString(output)).allTokens.all(filter::isTokenAllowed))
        assertEquals(120, GlslStage.parse(output).version)
    }

    @Test
    fun matrixVariantsAndNormalsUseTheInstanceWithoutCapturingOtherSymbols() {
        val source = patch(
            """
            #version 330 compatibility
            uniform mat4 gl_ModelViewMatrixExtra;
            vec3 normal(vec3 Normal) { return gl_NormalMatrix * gl_Normal + Normal; }
            void main() {
                mat4 source = gl_ModelViewMatrixInverseTranspose;
                mat4 inverseMvp = gl_ModelViewProjectionMatrixInverse;
                gl_Position = gl_ModelViewProjectionMatrix * gl_Vertex;
            }
            """.trimIndent(),
        )
        val result = GlslStage.parse(source)
        assertTrue(result.hasDeclaration("mat4", "gl_ModelViewMatrixExtra"))
        assertTrue(result.hasDeclaration("samplerBuffer", "_he_Transforms"))
        assertTrue(result.references("gl_Vertex").isEmpty())
        assertTrue(result.references("gl_ModelViewProjectionMatrix").isEmpty())
        assertEquals(1, result.function("normal").calls("_he_NormalMat").size)
        assertEquals(1, result.function("normal").references("Normal").size)
        assertEquals(1, result.function("normal").calls("_he_Normal").size)
        val main = result.function("main")
        assertEquals(1, main.call("transpose").calls("_he_ModelViewMat").size)
        assertEquals(2, main.calls("_he_ModelViewProjectionMat").size)
    }

    private fun patch(source: String): String {
        val key = StageKey("entities", ShaderStage.VERTEX)
        return ShaderPatchPlanner(listOf(irisInstancing)).plan(ShaderBackend.IRIS, ShaderSources(mapOf(key to source)))
            .changes.getValue(key)
    }
}
