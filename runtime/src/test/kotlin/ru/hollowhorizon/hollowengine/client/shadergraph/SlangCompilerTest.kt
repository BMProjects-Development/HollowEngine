package ru.hollowhorizon.hollowengine.client.shadergraph

import kotlin.test.*

class SlangCompilerTest {
    @Test
    fun `bundled compiler emits GLSL for both stages and recovers after failure`() {
        val bad = assertFailsWith<IllegalStateException> {
            SlangCompiler.glsl("void main() { unknownSymbol(); }", false)
        }
        assertContains(bad.message.orEmpty(), "unknownSymbol")
        for (vertex in listOf(false, true)) {
            val result = SlangCompiler.glsl("void main() {}", vertex)
            assertContains(result, "void main()")
        }
    }
}
