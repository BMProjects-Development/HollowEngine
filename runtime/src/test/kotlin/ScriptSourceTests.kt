import org.junit.jupiter.api.io.TempDir
import ru.hollowhorizon.hollowengine.bootstrap.runtime.RuntimePlatform
import ru.hollowhorizon.hollowengine.common.addons.HollowAddonDescriptorReader
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.scripting.ScriptContext
import ru.hollowhorizon.hollowengine.common.scripting.source.*
import java.io.File
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.test.*

class ScriptSourceTests {
    @Test
    fun `compiled metadata resolves file paths URIs and portable identities`(@TempDir root: File) {
        val file = root.resolve("a script.kts").apply { writeText("class Example") }
        val id = ScriptId("metadata-locations", file.name)
        ScriptRegistry.register(directorySource(id.namespace, root))
        try {
            ScriptRegistry.artifacts(id)
            assertEquals(id, ScriptRegistry.idOfLocation(file.path))
            assertEquals(id, ScriptRegistry.idOfLocation(file.toURI().toString()))
            assertEquals(id, ScriptRegistry.idOfLocation(id.qualified))
            assertNull(ScriptRegistry.idOfLocation("missing-namespace:missing.kts"))
        } finally {
            ScriptRegistry.unregister(id.namespace)
        }
    }

    @Test
    fun `unqualified paths keep their pre-namespace spelling when a local project is configured`(@TempDir root: File) {
        withLocalProject(root, "demo-pack") {
            val id = ScriptRegistry.parse("scripts/nodes/example.node.kts")
            assertEquals("demo-pack", id.namespace)
            assertEquals("nodes/example.node.kts", id.path)
            assertEquals("scripts/nodes/example.node.kts", ScriptRegistry.display(id))
        }
    }

    @Test
    fun `a path without the scripts prefix names the same script`(@TempDir root: File) {
        withLocalProject(root, "demo-pack") {
            assertEquals(
                ScriptRegistry.parse("scripts/nodes/example.node.kts"),
                ScriptRegistry.parse("nodes/example.node.kts"),
            )
        }
    }

    @Test
    fun `unqualified parse fails cleanly when no local project is configured`() {
        val previous = ScriptRegistry.project
        ScriptRegistry.reloadProject(null)
        try {
            assertNull(ScriptRegistry.projectNamespace)
            assertFailsWith<IllegalStateException> {
                ScriptRegistry.parse("scripts/nodes/example.node.kts")
            }
            assertEquals(ScriptId("my-addon", "nodes/example.node.kts"), ScriptRegistry.parse("my-addon:nodes/example.node.kts"))
        } finally {
            ScriptRegistry.reloadProject(previous)
        }
    }

    @Test
    fun `a qualified path names another namespace and stays qualified`() {
        val id = ScriptRegistry.parse("my-addon:nodes/example.node.kts")
        assertEquals("my-addon", id.namespace)
        assertEquals("nodes/example.node.kts", id.path)
        assertEquals("my-addon:nodes/example.node.kts", ScriptRegistry.display(id))
    }

    @Test
    fun `resolve uses the provided script context for unqualified paths and keeps explicit namespaces`() {
        val context = ScriptContext.forScript(ScriptId("story", "init.reload.kts"))
        assertEquals(ScriptId("story", "story.node.kts"), ScriptRegistry.resolve("scripts/story.node.kts", context))
        assertEquals(ScriptId("story", "story.node.kts"), ScriptRegistry.resolve("story.node.kts", context))
        assertEquals(ScriptId("other", "boss.node.kts"), ScriptRegistry.resolve("other:boss.node.kts", context))
    }

    @Test
    fun `the local project takes its namespace from plugin properties`(@TempDir root: File) {
        root.resolve("META-INF").mkdirs()
        root.resolve("META-INF/plugin.properties").writeText("id=my-pack\ndependsOn=other-addon\n")
        root.resolve("scripts").mkdirs()

        val source = assertNotNull(ProjectScriptSource.load(root))
        assertEquals("my-pack", source.namespace)
        assertEquals(listOf("other-addon"), source.dependencies)
    }

    @Test
    fun `a directory without plugin properties registers no local project`(@TempDir root: File) {
        assertNull(ProjectScriptSource.load(root))
    }

    @Test
    fun `a directory source lists and reads its scripts`(@TempDir root: File) {
        root.resolve("nodes").mkdirs()
        root.resolve("nodes/a.node.kts").writeText("// a")
        root.resolve("b.ui.kts").writeText("// b")
        root.resolve("c.story").writeText("Vitalik: hi")
        root.resolve("notes.txt").writeText("ignored")

        val source = directorySource("demo", root)
        assertEquals(
            listOf("b.ui.kts", "c.story", "nodes/a.node.kts"),
            source.list().map(ScriptId::path),
        )

        val artifacts = assertNotNull(source.read(ScriptId("demo", "nodes/a.node.kts")))
        assertEquals("// a", artifacts.sourceFile?.readText())
        assertNull(artifacts.precompiled)
    }

    @Test
    fun `a directory source refuses to escape its own directory`(@TempDir root: File) {
        root.resolve("scripts").mkdirs()
        root.resolve("outside.node.kts").writeText("// outside")

        val source = directorySource("demo", root.resolve("scripts"))
        assertNull(source.read(ScriptId("demo", "../outside.node.kts")))
    }

    @Test
    fun `imports resolve next to the importing script`(@TempDir root: File) {
        root.resolve("recipes").mkdirs()
        root.resolve("recipes/library.kts").writeText("// library")
        root.resolve("recipes/main.reload.kts").writeText("@file:Import(\"library.kts\")\n")

        withSource(directorySource("demo", root)) {
            val owner = ScriptId("demo", "recipes/main.reload.kts")
            assertEquals(ScriptId("demo", "recipes/library.kts"), ScriptImports.resolve(owner, "library.kts"))
        }
    }

    @Test
    fun `imports read from the file text match what is written there`() {
        val text = """
            @file:Import("library.kts", "other/second.kts")
            @file:Attach(net.minecraft.world.entity.LivingEntity::class)
        """.trimIndent()
        assertEquals(listOf("library.kts", "other/second.kts"), ScriptImports.parse(text))
    }

    @Test
    fun `a cross-namespace import needs a declared dependency`(@TempDir root: File) {
        val consumerRoot = root.resolve("consumer").apply { mkdirs() }
        val libraryRoot = root.resolve("library").apply { mkdirs() }
        consumerRoot.resolve("main.node.kts").writeText("@file:Import(\"library-addon:shared.kts\")\n")
        libraryRoot.resolve("shared.kts").writeText("// shared")

        withSource(directorySource("library-addon", libraryRoot)) {
            withSource(directorySource("consumer-addon", consumerRoot)) {
                val owner = ScriptId("consumer-addon", "main.node.kts")
                assertFailsWith<IllegalArgumentException> {
                    ScriptImports.resolve(owner, "library-addon:shared.kts")
                }
            }

            val declared = directorySource("consumer-addon", consumerRoot, dependencies = listOf("library-addon"))
            withSource(declared) {
                val owner = ScriptId("consumer-addon", "main.node.kts")
                assertEquals(
                    ScriptId("library-addon", "shared.kts"),
                    ScriptImports.resolve(owner, "library-addon:shared.kts"),
                )
            }
        }
    }

    @Test
    fun `the closure of a script contains everything it is built from`(@TempDir root: File) {
        root.resolve("a.node.kts").writeText("@file:Import(\"b.kts\")\n")
        root.resolve("b.kts").writeText("@file:Import(\"c.kts\")\n")
        root.resolve("c.kts").writeText("// leaf")

        withSource(directorySource("demo", root)) {
            val closure = ScriptImports.closure(ScriptId("demo", "a.node.kts"))
            assertEquals(listOf("a.node.kts", "b.kts", "c.kts"), closure.map(ScriptId::path))
        }
    }

    @Test
    fun `an import cycle does not loop forever`(@TempDir root: File) {
        root.resolve("a.node.kts").writeText("@file:Import(\"b.kts\")\n")
        root.resolve("b.kts").writeText("@file:Import(\"a.node.kts\")\n")

        withSource(directorySource("demo", root)) {
            val closure = ScriptImports.closure(ScriptId("demo", "a.node.kts"))
            assertEquals(listOf("a.node.kts", "b.kts"), closure.map(ScriptId::path))
        }
    }

    @Test
    fun `a namespace can always import from itself`() {
        assertTrue(ScriptRegistry.canImport("some-addon", "some-addon"))
    }

    @Test
    fun `an addon jar hands out its sources and its compiled artifacts`(@TempDir directory: File) {
        val archive = directory.resolve("addon.jar")
        JarOutputStream(archive.outputStream()).use { jar ->
            jar.putNextEntry(JarEntry("scripts/quest.node.kts"))
            jar.write("// quest".toByteArray())
            jar.closeEntry()
            jar.putNextEntry(JarEntry("META-INF/hollowengine/scripts/quest.node.kts.jar"))
            jar.write(byteArrayOf(1, 2, 3))
            jar.closeEntry()
            jar.putNextEntry(JarEntry("scripts/stories/quest.story"))
            jar.write("Виталик: Привет".toByteArray())
            jar.closeEntry()
            jar.putNextEntry(JarEntry("ru/example/Ignored.class"))
            jar.write(byteArrayOf(4))
            jar.closeEntry()
        }

        val source = AddonScriptSource(
            namespace = "jar-addon",
            archive = archive,
            classLoader = ScriptSourceTests::class.java.classLoader,
            classpath = listOf(archive),
            dependencies = emptyList(),
            fingerprint = "1.0.0",
            storageKey = "test-storage-key",
        )
        try {
            assertEquals(
                listOf(
                    ScriptId("jar-addon", "quest.node.kts"),
                    ScriptId("jar-addon", "stories/quest.story"),
                ),
                source.list(),
            )

            val artifacts = assertNotNull(source.read(ScriptId("jar-addon", "quest.node.kts")))
            assertEquals("// quest", artifacts.sourceFile?.readText())
            assertEquals(listOf<Byte>(1, 2, 3), artifacts.precompiled?.readBytes()?.toList())

            val story = assertNotNull(source.read(ScriptId("jar-addon", "stories/quest.story")))
            assertEquals("Виталик: Привет", story.sourceFile?.readText())
            assertNull(story.precompiled)
        } finally {
            DirectoryManager.SCRIPT_SOURCE_CACHE.resolve("jar-addon").deleteRecursively()
            DirectoryManager.SCRIPT_BUNDLE_CACHE.resolve("jar-addon").deleteRecursively()
        }
    }

    private fun withLocalProject(root: File, id: String, block: () -> Unit) {
        root.resolve("META-INF").mkdirs()
        root.resolve("META-INF/plugin.properties").writeText("id=$id\n")
        root.resolve("scripts").mkdirs()
        val previous = ScriptRegistry.project
        ScriptRegistry.reloadProject(ProjectScriptSource.load(root))
        try {
            block()
        } finally {
            ScriptRegistry.reloadProject(previous)
        }
    }

    private fun directorySource(
        namespace: String,
        directory: File,
        dependencies: List<String> = emptyList(),
    ) = DirectoryScriptSource(
        namespace = namespace,
        directory = directory,
        classLoader = ScriptSourceTests::class.java.classLoader,
        dependencies = dependencies,
    )

    private fun withSource(source: DirectoryScriptSource, block: () -> Unit) {
        ScriptRegistry.register(source)
        try {
            block()
        } finally {
            ScriptRegistry.unregister(source.namespace)
        }
    }
}
