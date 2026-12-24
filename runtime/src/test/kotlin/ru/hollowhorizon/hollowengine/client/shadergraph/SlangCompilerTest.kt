package ru.hollowhorizon.hollowengine.client.shadergraph

import net.minecraft.SharedConstants
import org.junit.jupiter.api.io.TempDir
import ru.hollowhorizon.hollowengine.common.addons.project.ProjectExportOptions
import ru.hollowhorizon.hollowengine.common.addons.project.ProjectExporter
import ru.hollowhorizon.hollowengine.common.addons.project.ProjectProperties
import java.io.File
import java.util.jar.JarFile
import kotlin.test.*

class SlangCompilerTest {
    @BeforeTest
    fun detectGameVersion() {
        SharedConstants.tryDetectVersion()
    }

    @Test
    fun `export bakes dependencies from disk without opening the material first`(@TempDir root: File) {
        for (path in listOf("materials/examples/pulse_waves.material", "shaders/graph/pulse.shadergraph", "shaders/graph/waves.slang")) {
            val file = root.resolve("assets/hollowengine/$path")
            file.parentFile.mkdirs()
            file.writeText(requireNotNull(javaClass.getResource("/assets/hollowengine/$path")).readText())
        }
        val output = root.resolve("example.jar")
        fun export(): String {
            ProjectExporter.writeAddon(
                ProjectExportOptions(output, includeSources = false),
                ProjectProperties(id = "test", name = "Test"), projectRoot = root,
            )
            return JarFile(output).use { jar ->
                val stage = jar.entries().asSequence().single { it.name.endsWith(".frag.glsl") }
                assertContains(jar.getInputStream(stage).bufferedReader().use { it.readText() }, "void main()")
                stage.name
            }
        }
        val original = export()
        val waves = root.resolve("assets/hollowengine/shaders/graph/waves.slang")
        val module = waves.resolveSibling("frequency.slang")
        module.writeText("float frequency() { return 18.0; }")
        waves.writeText("import hollowengine.graph.frequency;\n" + waves.readText().replace("18.0", "frequency()"))
        val imported = export()
        assertNotEquals(original, imported)
        module.writeText("float frequency() { return 24.0; }")
        assertNotEquals(imported, export())
    }

    @Test
    fun `SDK compiler emits GLSL for both stages and recovers after failure`() {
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
