import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Computable
import org.jetbrains.kotlin.fir.FirSession
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import ru.hollowhorizon.hollowengine.common.ScriptingEnvironmentImpl
import ru.hollowhorizon.hollowengine.common.scripting.ScriptClassProvider
import ru.hollowhorizon.hollowengine.common.scripting.deobf.mappings.Mappings
import ru.hollowhorizon.hollowengine.common.scripting.ide.CompletionItem
import ru.hollowhorizon.hollowengine.common.scripting.ide.Diagnostic
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

abstract class CompilerPluginAnalysisScript

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CompilerPluginAnalysisTest {
    private val fixture = AnalysisEnvironmentTestFixture {
        ScriptingEnvironmentImpl(
            javaHome = File(System.getProperty("java.home")),
            classpath = testClasspath(),
            scriptTypes = listOf(
                ScriptClassProvider(
                    extension = ".analysis.kts",
                    baseClass = CompilerPluginAnalysisScript::class.qualifiedName!!,
                ),
                ScriptClassProvider(
                    extension = "ui.kts",
                    baseClass = "ru.hollowhorizon.hollowengine.common.scripting.ui.UiScript",
                    defaultImports = listOf("ru.hollowhorizon.hollowengine.client.ui.*"),
                ),
            ),
            mappings = Mappings.EMPTY,
        )
    }

    @BeforeAll
    fun startEnvironment() = fixture.start()

    @AfterEach
    fun resetEnvironment() = fixture.reset()

    @AfterAll
    fun closeEnvironment() = fixture.close()

    @Test
    fun `analysis understands compose function types and call context`() {
        withEnvironment { environment ->
            assertNoErrors(
                environment.analyzer.diagnostic(
                    "compose.analysis.kts",
                    """
                        @androidx.compose.runtime.Composable
                        fun Demo() {
                            androidx.compose.runtime.key(1) { }
                        }
                    """.trimIndent(),
                )
            )

            val contextErrors = environment.analyzer.diagnostic(
                "invalid-compose-context.analysis.kts",
                """
                    @androidx.compose.runtime.Composable
                    fun Child() = Unit

                    fun InvalidCaller() {
                        Child()
                    }
                """.trimIndent(),
            ).filter { it.severity.isError() }
            assertTrue(
                contextErrors.any { it.message.contains("Composable invocations can only happen") },
                contextErrors.toString(),
            )
        }
    }

    @Test
    fun `analysis resolves the real ui composable receiver`() {
        withEnvironment { environment ->
            val code = """
                screen("test:screen") {
                    content {
                        val serverBound = isServerBound
                    }
                }
            """.trimIndent()
            assertNoErrors(environment.analyzer.diagnostic("screen.ui.kts", code))

            val completionCode = """
                screen("test:completion") {
                    content {
                        isSer<caret>
                    }
                }
            """.trimIndent()
            val caret = completionCode.indexOf("<caret>")
            val source = completionCode.replace("<caret>", "")
            val completions = environment.analyzer.collectCompletions(
                "completion.ui.kts",
                source,
                caret,
            )
            assertTrue(
                completions.any { it.name == "isServerBound" },
                completions.toString(),
            )
        }
    }

    @Test
    fun `binary and resolvable libraries keep compatible plugin providers`() {
        withEnvironment { environment ->
            val analyzer = environment.analyzer
            val library = analyzer.libraries.single { !it.isSdk }
            val (resolvableSession, binarySession) = ApplicationManager.getApplication().runReadAction(
                Computable {
                    CompilerPluginSessionTestBridge.getSession(
                        analyzer.project,
                        library,
                        false,
                    ) to CompilerPluginSessionTestBridge.getSession(
                        analyzer.project,
                        library,
                        true,
                    )
                },
            )

            assertEquals(FirSession.Kind.Source, resolvableSession.kind)
            assertFalse(CompilerPluginSessionTestBridge.hasBinaryLibraryProvider(resolvableSession))
            assertTrue(CompilerPluginSessionTestBridge.hasComposeFunctionTypeKind(resolvableSession))

            assertEquals(FirSession.Kind.Library, binarySession.kind)
            assertTrue(CompilerPluginSessionTestBridge.hasBinaryLibraryProvider(binarySession))
            assertTrue(CompilerPluginSessionTestBridge.hasComposeFunctionTypeKind(binarySession))
        }
    }

    @Test
    fun `script analysis and execution share generated component schema`() {
        withEnvironment { environment ->
            val code = """
                import kotlinx.serialization.SerialName
                import kotlinx.serialization.Serializable
                import ru.hollowhorizon.hollowengine.api.Persistent
                import ru.hollowhorizon.hollowengine.api.Registerable
                import ru.hollowhorizon.hollowengine.api.SchemaType
                import ru.hollowhorizon.hollowengine.api.Syncable
                import ru.hollowhorizon.hollowengine.api.schema.*
                import ru.hollowhorizon.hollowengine.common.scene.Component
                import ru.hollowhorizon.hollowengine.common.scene.cloneConfig

                @Serializable @SchemaType
                data class State(var secret: Int)

                @Serializable
                data class External(val items: MutableList<Int>) : SchemaCopyable {
                    override fun copyForSchema() = External(items.toMutableList())
                }

                @Serializable
                @Registerable
                @SerialName("test:script_component")
                data class Behavior(@Syncable @SerialName("weight") var factor: Float, val state: State)

                @Registerable
                @SerialName("test:script_live_component")
                class LiveBehavior(var state: State = State(1)) : Component() {
                    var extra = listOf(External(mutableListOf(1)))
                }

                @Registerable @Persistent @Syncable
                @SerialName("test:script_marker")
                class Marker : Component()

                val marker = Marker().schema()
                check(marker.persistent && marker.syncable && marker.fields.isEmpty())
                val live = LiveBehavior(State(5))
                check(!live.schema().persistent && !live.schema().syncable)
                val config = live.cloneConfig()
                check(config.state.secret == 5)
                config.extra.single().items += 2
                check(live.extra.single().items == listOf(1))
                config.state.secret = 6
                check(live.state.secret == 5)

                val behavior = Behavior(0.1f, State(4))
                val factor = behavior[Behavior::factor]
                check(factor.descriptor.key == "weight")
                factor.setLocal(0.9f)
                check(factor.value == 0.9f)
                check(behavior[Behavior::state].value === behavior.state)
                check(behavior.state.schema().fields.single().key == "secret")
                check(behavior.factor == 0.9f)
                check(behavior.copy().factor == 0.9f)
                check(behavior.schema().syncedFields.map { it.key } == listOf("weight"))
                check(Behavior.serializer().descriptor.elementsCount == 2)
                val generated: Any = behavior
                val invalid = runCatching { (generated as GeneratedAccess).heRead(-1) }
                check(invalid.exceptionOrNull() is IndexOutOfBoundsException)

                @SchemaType data class Inventory(val entries: List<State>)
                val inventory = Inventory(listOf(behavior.state))
                val first = inventory.copyForSchema() as Inventory
                val draft = first.copyForSchema() as Inventory
                behavior.state.secret = 7
                draft.entries.single().secret = 8
                check(first.entries.single().secret == 4)
            """.trimIndent()
            val path = "schema.analysis.kts"
            assertNoErrors(environment.analyzer.diagnostic(path, code))
            environment.compiler.compile(path, code).getOrThrow().execute<Any>().getOrThrow()
        }
    }

    @Test
    fun `script schema rejects mutable values without an ownership contract`() {
        withEnvironment { environment ->
            val code = """
                import ru.hollowhorizon.hollowengine.api.SchemaType

                @kotlinx.serialization.Serializable data class MutablePayload(var count: Int)
                @SchemaType data class Leaf(val raw: StringBuilder)
                @SchemaType data class Exposed(@JvmField val unsafeField: Int)
                @SchemaType data class Root(
                    var payload: MutablePayload,
                    var concrete: ArrayList<Int>,
                    val elements: MutableList<Any>,
                    val nested: Leaf
                )
            """.trimIndent()
            val path = "invalid-schema.analysis.kts"
            val diagnostics = environment.analyzer.diagnostic(path, code)
            val message = diagnostics.toString()
            for (name in listOf("payload", "concrete", "elements", "nested")) {
                assertTrue("Cannot manage component property '$name'" in message, message)
            }
            assertTrue("Component property 'unsafeField' cannot expose its backing field" in message, message)
            assertTrue(environment.compiler.compile(path, code).isFailure)
        }
    }

    @Test
    fun `serialization does not provide a copy contract for component fields`() {
        withEnvironment { environment ->
            val code = """
                import kotlinx.serialization.*
                import ru.hollowhorizon.hollowengine.api.*
                import ru.hollowhorizon.hollowengine.common.scene.Component

                object Declarations {
                    @Serializable data class Payload(val items: List<Int>)
                    @Polymorphic interface Entry
                    abstract class Parent : Component() {
                        val inherited = Payload(emptyList())
                        @Local val ignored = Payload(emptyList())
                    }
                    @Registerable class Example : Parent() {
                        lateinit var delayed: Payload
                        val plain = Payload(emptyList())
                        @Contextual var encoded = Payload(emptyList())
                        val nested: Map<String, List<Payload?>> = emptyMap()
                        var unknown: Entry? = null
                        @Local val scratch = Payload(emptyList())
                    }
                }
            """.trimIndent()
            val path = "unsupported-copy.analysis.kts"
            val errors = environment.analyzer.diagnostic(path, code).toString()
            for (field in listOf("plain", "encoded", "nested", "unknown", "inherited", "delayed")) {
                assertTrue("property '$field': no copy strategy" in errors, errors)
            }
            assertTrue("property 'scratch'" !in errors && "property 'ignored'" !in errors, errors)
            val failure = environment.compiler.compile(path, code).exceptionOrNull()
            assertTrue("property 'plain': no copy strategy" in failure?.message.orEmpty(), failure.toString())
        }
    }

    @Test
    fun `live components report missing defaults and conflicting field policies`() {
        withEnvironment { environment ->
            val code = """
                import ru.hollowhorizon.hollowengine.api.*
                import ru.hollowhorizon.hollowengine.common.scene.Component

                @Registerable class Bad(val count: Int) : Component() {
                    @Local @Persistent var cache = 0
                    var unsupported = StringBuilder()
                }
            """.trimIndent()
            val path = "invalid-component.analysis.kts"
            val diagnostics = environment.analyzer.diagnostic(path, code).toString()
            for (message in listOf("without mandatory arguments", "@Local conflicts", "property 'unsupported'")) {
                assertTrue(message in diagnostics, diagnostics)
            }
            assertTrue(environment.compiler.compile(path, code).isFailure)
        }
    }

    @Test
    fun `analysis exposes serialization generated declarations`() {
        withEnvironment { environment ->
            val code = """
                @kotlinx.serialization.Serializable
                data class Payload(val value: String)

                val payloadSerializer = Payload.serializer()
            """.trimIndent()
            assertNoErrors(environment.analyzer.diagnostic("serialization.analysis.kts", code))

            val completionCode = """
                @kotlinx.serialization.Serializable
                data class CompletionPayload(val value: String)

                val payloadSerializer = CompletionPayload.ser<caret>
            """.trimIndent()
            val caret = completionCode.indexOf("<caret>")
            val source = completionCode.replace("<caret>", "")
            val completions = environment.analyzer.collectCompletions(
                "serialization-completion.analysis.kts",
                source,
                caret,
            )
            assertTrue(
                completions.any { it.name == "serializer" },
                completions.toString(),
            )
        }
    }

    @Test
    fun `ui modifier completions include extensions on the companion and chained values`() {
        withEnvironment { environment ->
            assertNoErrors(environment.analyzer.diagnostic("modifier-calls.ui.kts", """
                screen("test:modifier") {
                    content {
                        val modifier = Modifier.gap(4.px).padding(8.px)
                    }
                }
            """.trimIndent()))

            val receivers = listOf("Modifier", "Modifier.Companion", "Modifier.gap(4.px)", "UiModifier")
            for ((index, receiver) in receivers.withIndex()) {
                for (prefix in listOf("", "pa")) {
                    val aliasImport = if (receiver == "UiModifier") {
                        "import ru.hollowhorizon.hollowengine.client.ui.Modifier as UiModifier\n"
                    } else ""
                    val text = aliasImport + "val modifier = $receiver.$prefix"
                    val items = environment.analyzer.collectCompletions(
                        "modifier-$index-${prefix.length}.ui.kts", text, text.length,
                    )
                    assertTrue(items.any { it.name == "padding" }, "$receiver.$prefix: $items")
                    if (prefix.isEmpty()) assertTrue(items.any { it.name == "gap" }, "$receiver: $items")
                }
            }
        }
    }

    @Test
    fun `class receiver completions include applicable companion extensions without instance members`() {
        withEnvironment { environment ->
            val declarations = """
                open class ReceiverBase
                object Instance : ReceiverBase()
                class Receiver {
                    companion object : ReceiverBase() {
                        fun ownMember() = Unit
                    }
                    fun instanceOnly() = Unit
                }
                fun ReceiverBase.applicableExtension() = Unit
                val ReceiverBase.extensionProperty: Int get() = 0
                fun String.unrelatedExtension() = Unit
            """.trimIndent()
            for (receiver in listOf("Receiver", "Instance")) {
                val text = "$declarations\n$receiver."
                val items = environment.analyzer.collectCompletions("$receiver-extensions.analysis.kts", text, text.length)
                if (receiver == "Receiver") assertTrue(items.any { it.name == "ownMember" }, items.toString())
                assertTrue(items.any { it.name == "applicableExtension" }, items.toString())
                assertTrue(items.any { it.name == "extensionProperty" }, items.toString())
                assertFalse(items.any { it.name == "instanceOnly" || it.name == "unrelatedExtension" }, items.toString())
            }
            val text = "$declarations\nReceiverBase."
            val items = environment.analyzer.collectCompletions("no-companion.analysis.kts", text, text.length)
            assertFalse(items.any { it.name == "applicableExtension" }, items.toString())
        }
    }

    @Test
    fun `companion receiver completions offer importable extensions`() {
        withEnvironment { environment ->
            val text = """
                import ru.hollowhorizon.hollowengine.client.ui.Modifier
                val modifier = Modifier.pa
            """.trimIndent()
            val items = environment.analyzer.collectCompletions("importable-modifier.analysis.kts", text, text.length)
            val declarations = items.filterIsInstance<CompletionItem.Declaration>()
            assertTrue(declarations.any { it.name == "padding" && it.import }, items.toString())
        }
    }

    private fun withEnvironment(block: (ScriptingEnvironmentImpl) -> Unit) {
        block(fixture.environment)
    }

    private fun assertNoErrors(diagnostics: List<Diagnostic>) {
        val errors = diagnostics.filter { it.severity.isError() }
        assertTrue(errors.isEmpty(), errors.toString())
    }

    private fun testClasspath(): List<File> {
        return System.getProperty("java.class.path")
            .split(File.pathSeparator)
            .asSequence()
            .filter(String::isNotBlank)
            .map(::File)
            .filter(File::exists)
            .distinctBy { it.absoluteFile.normalize() }
            .toList()
    }
}
