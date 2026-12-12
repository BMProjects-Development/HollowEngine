import ru.hollowhorizon.hollowengine.api.schema.ComponentSchema
import ru.hollowhorizon.hollowengine.common.ScriptingEnvironmentImpl
import ru.hollowhorizon.hollowengine.common.scripting.DefaultScriptDefinitions
import ru.hollowhorizon.hollowengine.common.scripting.deobf.mappings.Mappings
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class SceneNodeScriptCompilationTest {
    @Test
    fun `node script can access the server scene and register synchronous cleanup`() {
        val environment = ScriptingEnvironmentImpl(
            javaHome = File(System.getProperty("java.home")),
            classpath = System.getProperty("java.class.path").split(File.pathSeparator)
                .filter(String::isNotBlank).map(::File).filter(File::exists),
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
                    root.setComponent(id, sound.copy(autoPlay = false))
                    @Local val copy = serverScene.create("copy")
                    ScenePrefab.capture(root).applyTo(copy)
                    onStop {
                        copy.remove()
                        root.remove()
                    }
                """.trimIndent(),
            ).getOrThrow()
            assertEquals(1, script.implicitReceiverCount)
        } finally {
            environment.close()
        }
    }

    @Test
    fun `node script attached to SceneObject compiles with SceneObject receiver and explicit host properties`() {
        val environment = ScriptingEnvironmentImpl(
            javaHome = File(System.getProperty("java.home")),
            classpath = System.getProperty("java.class.path").split(File.pathSeparator)
                .filter(String::isNotBlank).map(::File).filter(File::exists),
            scriptTypes = listOf(assertNotNull(DefaultScriptDefinitions.providerFor("attached.node.kts"))),
            mappings = Mappings.EMPTY,
            debugOutput = false,
        )
        try {
            val script = environment.compiler.compile(
                "attached.node.kts",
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
            assertEquals(2, script.implicitReceiverCount)
            val schema = ComponentSchema.forClass(script.type.java)
            assertEquals(listOf("balance"), schema.persistent.map { it.key })
            assertEquals(listOf("visible"), schema.synced.map { it.key })
        } finally {
            environment.close()
        }
    }
}
