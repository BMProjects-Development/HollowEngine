import org.junit.jupiter.api.io.TempDir
import ru.hollowhorizon.hollowengine.common.ScriptingEnvironmentImpl
import ru.hollowhorizon.hollowengine.common.scripting.ScriptClassProvider
import ru.hollowhorizon.hollowengine.common.scripting.ScriptContext
import ru.hollowhorizon.hollowengine.common.scripting.ScriptLoader
import ru.hollowhorizon.hollowengine.common.scripting.ScriptingEnvironment
import ru.hollowhorizon.hollowengine.common.scripting.annotations.Import
import ru.hollowhorizon.hollowengine.common.scripting.annotations.SharedScript
import ru.hollowhorizon.hollowengine.common.scripting.cache.ScriptCache
import ru.hollowhorizon.hollowengine.common.scripting.compiling.SharedScriptClasses
import ru.hollowhorizon.hollowengine.common.scripting.compiling.loadKotlinCompiledScriptFromJar
import ru.hollowhorizon.hollowengine.common.scripting.deobf.mappings.Mappings
import ru.hollowhorizon.hollowengine.common.scripting.source.DirectoryScriptSource
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptId
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptRegistry
import java.io.File
import kotlin.script.experimental.api.constructorArgs
import kotlin.script.experimental.api.implicitReceivers
import kotlin.test.Test
import kotlin.test.assertEquals

abstract class ContextRecordingScript(val recorded: MutableList<String>)

class HostReceiver(val tag: String)

context(scriptContext: ScriptContext)
fun resolveInContext(path: String): String = ScriptRegistry.resolve(path, scriptContext).qualified

class ScriptContextExecutionTest {
    @Test
    fun `scripts resolve unqualified paths in their own namespace across lambdas, imports, shared scripts, and cached jars`(
        @TempDir root: File,
    ) {
        val libDir = root.resolve("lib").apply { mkdirs() }
        val storyDir = root.resolve("story").apply { mkdirs() }
        val libNs = "ctx-lib"
        val storyNs = "ctx-story"

        libDir.resolve("shared.kts").writeText(
            """
                @file:SharedScript
                fun libTarget() = resolveInContext("scripts/lib_node.node.kts")
                context(ctx: ScriptContext)
                fun callerTarget() = resolveInContext("scripts/caller_node.node.kts")
            """.trimIndent(),
        )
        storyDir.resolve("helper.kts").writeText(
            """
                fun helperTarget() = resolveInContext("scripts/helper_node.node.kts")
            """.trimIndent(),
        )
        storyDir.resolve("entry.ctx.kts").writeText(
            """
                @file:Import("helper.kts", "$libNs:shared.kts")

                val deferred: () -> String = { resolveInContext("scripts/story.node.kts") }
                recorded += tag + ":" + deferred()
                recorded += resolveInContext("other:explicit.node.kts")
                recorded += resolveInContext("scripts/override.node.kts", scriptContext = ScriptContext.forNamespace("manual"))
                recorded += helperTarget()
                recorded += libTarget()
                recorded += callerTarget()
            """.trimIndent(),
        )

        val defaultImports = listOf(
            Import::class.qualifiedName!!,
            SharedScript::class.qualifiedName!!,
            "resolveInContext",
        )
        val environment = ScriptingEnvironmentImpl(
            javaHome = File(System.getProperty("java.home")),
            classpath = classpath(),
            scriptTypes = listOf(
                ScriptClassProvider("kts", "kotlin.Any", defaultImports),
                ScriptClassProvider(
                    extension = ".ctx.kts",
                    baseClass = ContextRecordingScript::class.qualifiedName!!,
                    defaultImports = defaultImports,
                    implicitReceivers = listOf(HostReceiver::class),
                ),
            ),
            mappings = Mappings.EMPTY,
            debugOutput = false,
        )

        val libSource = DirectoryScriptSource(libNs, libDir, javaClass.classLoader, fingerprint = "1")
        val storySource = DirectoryScriptSource(
            storyNs,
            storyDir,
            javaClass.classLoader,
            dependencies = listOf(libNs),
            fingerprint = "1",
        )
        ScriptRegistry.register(libSource)
        ScriptRegistry.register(storySource)
        ScriptingEnvironment.INSTANCE = environment
        try {
            val id = ScriptId(storyNs, "entry.ctx.kts")
            val expected = listOf(
                "host:$storyNs:story.node.kts",
                "other:explicit.node.kts",
                "manual:override.node.kts",
                "$storyNs:helper_node.node.kts",
                "$libNs:lib_node.node.kts",
                "$storyNs:caller_node.node.kts",
            )

            val firstRun = mutableListOf<String>()
            ScriptLoader.execute<ContextRecordingScript>(id) {
                constructorArgs(firstRun as Any)
                implicitReceivers(HostReceiver("host"))
            }.getOrThrow()
            assertEquals(expected, firstRun)

            // Re-run straight from the cached jar without the compiler available.
            ScriptingEnvironment.clear()
            SharedScriptClasses.clearInstances()
            val cachedJar = ScriptCache.artifact(id)
            val secondRun = mutableListOf<String>()
            cachedJar.loadKotlinCompiledScriptFromJar(javaClass.classLoader).execute<ContextRecordingScript> {
                constructorArgs(secondRun as Any)
                implicitReceivers(HostReceiver("host"))
            }.getOrThrow()
            assertEquals(expected, secondRun)
        } finally {
            SharedScriptClasses.clearInstances()
            ScriptRegistry.unregister(storyNs)
            ScriptRegistry.unregister(libNs)
            ScriptingEnvironment.clear()
            environment.close()
        }
    }

    private fun classpath(): List<File> =
        System.getProperty("java.class.path").split(File.pathSeparator)
            .filter(String::isNotBlank)
            .map(::File)
            .filter(File::exists)
}
