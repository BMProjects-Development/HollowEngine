import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import ru.hollowhorizon.hollowengine.api.schema.ComponentSchema
import ru.hollowhorizon.hollowengine.api.schema.GeneratedAccess
import ru.hollowhorizon.hollowengine.common.ScriptingEnvironmentImpl
import ru.hollowhorizon.hollowengine.common.scene.ComponentRules
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.scripting.DefaultScriptDefinitions
import ru.hollowhorizon.hollowengine.common.scripting.annotations.Attach
import ru.hollowhorizon.hollowengine.common.scripting.annotations.ServerSide
import ru.hollowhorizon.hollowengine.common.scripting.deobf.mappings.Mappings
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeBinding
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeScript
import java.io.File
import java.util.*
import kotlin.script.experimental.api.constructorArgs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SceneNodeScriptCompilationTest {
    @Test
    fun `compiled node instances own distinct generated fields without a game server`() {
        val path = "wallet.node.kts"
        val provider = assertNotNull(DefaultScriptDefinitions.providerFor(path)).copy(implicitReceivers = emptyList())
        val environment = ScriptingEnvironmentImpl(
            javaHome = File(System.getProperty("java.home")),
            classpath = System.getProperty("java.class.path").split(File.pathSeparator).filter(String::isNotBlank)
                .map(::File).filter(File::exists),
            scriptTypes = listOf(provider),
            mappings = Mappings.EMPTY,
            debugOutput = false,
        )
        val scope = CoroutineScope(Dispatchers.Unconfined)
        try {
            val program = environment.compiler.compile(
                path, """
                @file:AllowMultiple
                @file:RootOnly
                @Persistent @Syncable @SerialName("balance") var money = 1
                @Local val scratch = Any()
                server { money += 2 }
                client { money += 7 }
                AnimatorComponent().let { animator ->
                    animator[AnimatorComponent::animator].setLocal("test:sample.animator")
                    check(animator.animator == "test:sample.animator")
                }
            """.trimIndent()
            ).getOrThrow()
            val rules = ComponentRules.of(program.type.java)
            assertTrue(rules.rootOnly && rules.allowMultiple, program.type.java.annotations.contentToString())
            Scene(SceneContext.SERVER).use { scene ->
                fun create(): GeneratedAccess = program.execute<NodeScript> {
                    constructorArgs(path, NodeBinding(scene, UUID.randomUUID(), scope))
                }.getOrThrow() as GeneratedAccess

                val first = create()
                val second = create()
                assertTrue(program.type.isInstance(first) && program.type.isInstance(second))
                val schema = assertNotNull(ComponentSchema.of(first))
                assertEquals(listOf("money"), schema.fields.map { it.name })
                assertEquals(listOf("balance"), schema.syncedFields.map { it.key })
                assertEquals(schema.syncedFields, schema.persistentFields)
                val index = schema.property("money").index
                assertEquals(3, first.heRead(index))
                first.heAssign(index, 12)
                assertEquals(12, first.heRead(schema.property("money").index))
                assertEquals(3, second.heRead(schema.property("money").index))
            }
        } finally {
            scope.cancel()
            environment.close()
        }
    }

    @Test
    fun `node script can access the server scene and register synchronous cleanup`() {
        val environment = ScriptingEnvironmentImpl(
            javaHome = File(System.getProperty("java.home")),
            classpath = System.getProperty("java.class.path").split(File.pathSeparator).filter(String::isNotBlank)
                .map(::File).filter(File::exists),
            scriptTypes = listOf(assertNotNull(DefaultScriptDefinitions.providerFor("scene.node.kts"))),
            mappings = Mappings.EMPTY,
            debugOutput = false,
        )
        try {
            val script = environment.compiler.compile(
                "scene.node.kts",
                """
                    import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
                    import ru.hollowhorizon.hollowengine.common.sounds.Sound

                    @Local val root = serverScene.create("example")
                    @Local val sound = Sound()
                    @Local val id = root.attach(sound)
                    sound.autoPlay = false
                    @Local val copy = serverScene.create("copy")
                    ScenePrefab.capture(root).applyTo(copy)
                    onStop {
                        copy.remove()
                        root.remove()
                    }
                """.trimIndent(),
            ).getOrThrow()
            assertEquals(0, script.implicitReceiverCount)
        } finally {
            environment.close()
        }
    }

    @Test
    fun `node script attached to SceneObject compiles with SceneObject receiver and explicit host properties`() {
        val environment = ScriptingEnvironmentImpl(
            javaHome = File(System.getProperty("java.home")),
            classpath = System.getProperty("java.class.path").split(File.pathSeparator).filter(String::isNotBlank)
                .map(::File).filter(File::exists),
            scriptTypes = listOf(assertNotNull(DefaultScriptDefinitions.providerFor("attached.node.kts"))),
            mappings = Mappings.EMPTY,
            debugOutput = false,
        )
        try {
            val path = "attached.node.kts"
            val invalid = """
                @file:Attach(SceneObject::class)
                @Local @Persistent var cache = 0
                @kotlinx.serialization.Serializable data class Payload(val data: List<Int>)
                @kotlinx.serialization.Contextual val unsupported = Payload(emptyList())
                var invalidItems: List<List<StringBuilder>> = emptyList()
                var amount = 0
                    set(value) { field = value }
            """.trimIndent()
            val errors = environment.analyzer.diagnostic(path, invalid).toString()
            for (message in listOf("@Local conflicts", "invalidItems", "property 'unsupported': no copy strategy", "custom accessors require @Local")) {
                assertTrue(message in errors, errors)
            }
            val failure = assertNotNull(environment.compiler.compile(path, invalid).exceptionOrNull())
            assertTrue("property 'unsupported': no copy strategy" in failure.message.orEmpty(), failure.toString())
            val corrected = """
                @file:Attach(SceneObject::class)
                @Local var cache = 0
                var items: List<List<Int>> = emptyList()
                @Persistent var amount = 0
            """.trimIndent()
            val remaining = environment.analyzer.diagnostic(path, corrected).filter { it.severity.isError() }
            assertTrue(remaining.isEmpty(), remaining.toString())
            val script = environment.compiler.compile(
                path,
                """
                    @file:Attach(SceneObject::class)

                    import ru.hollowhorizon.hollowengine.common.sounds.Sound

                    @Persistent @SerialName("balance") var money = 0
                    @Syncable var visible = true
                    @Local val cache = Any()
                    onSave { it.tag.putInt("manual", money) }
                    onLoad { money += it.tag.getInt("manual") }
                    @Local val child = create("emitter")
                    @Local val attachedId = child.attach(Sound())
                    @Local val currentOwner = sceneObject
                    @Local val hostEntity = entity
                    @Local val hostLevel = level
                    onUpdate {
                        if (currentOwner == null) remove()
                    }
                    onStop {
                        if (currentOwner != null && hostEntity == null && hostLevel == null) {
                            detach(attachedId)
                        }
                    }
                """.trimIndent(),
            ).getOrThrow()
            assertEquals(1, script.implicitReceiverCount)
            assertNotNull(script.type.java.getAnnotation(Attach::class.java))
            val ui = environment.compiler.compile("button.node.kts", """
                @file:ClientSide
                @file:Attach(SceneObject::class)
                import ru.hollowhorizon.hollowengine.common.ui.scene.UiButton
                var button: UiButton? by componentRef()
                onClick(::button) { player -> println(player.uuid) }
                onHover(::button) { inside -> println(inside) }
            """.trimIndent()).getOrThrow()
            assertTrue(ui.isClientSide)
            assertEquals(1, ui.implicitReceiverCount)
            assertEquals("button", ComponentSchema.forClass(ui.type.java).configuration.single().key)
            val server = environment.compiler.compile("only.node.kts", """
                @file:ServerSide
                server { onStart { println(serverScene) } }
            """.trimIndent()).getOrThrow()
            assertNotNull(server.type.java.getAnnotation(ServerSide::class.java))
            val schema = ComponentSchema.forClass(script.type.java)
            assertEquals(listOf("balance"), schema.persistentFields.map { it.key })
            assertEquals(listOf("visible"), schema.syncedFields.map { it.key })
        } finally {
            environment.close()
        }
    }
}
