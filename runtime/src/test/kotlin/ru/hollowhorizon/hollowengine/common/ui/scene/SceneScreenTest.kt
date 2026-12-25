package ru.hollowhorizon.hollowengine.common.ui.scene

import java.util.UUID
import kotlin.test.*
import kotlinx.coroutines.*
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.ui.scene.SceneScreen
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scripting.nodes.*
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptId

class SceneScreenTest : UiSceneFixture() {
    private val client = object : SceneContext { override val side = LogicalSide.CLIENT }

    @Test
    fun onlyAnExplicitActiveProjectionCanRouteInput() {
        Scene(client).use { scene ->
            val stage = scene.create("cutscene")
            val panel = stage.create("dialogue")
            panel.addComponent<UiSurface>()
            val button = panel.control("open")
            button.componentOfType<UiAction>()!!.server = true
            val sent = mutableListOf<SceneUiRequest>()
            SceneScreen(stage, gameHud = false, send = sent::add).use { screen ->
                fun click() {
                    screen.publish()
                    screen.host.draw()
                    screen.host.runtime.mouseClicked(10f, 10f, 0)
                    screen.host.runtime.mouseReleased(10f, 10f, 0)
                }
                click()
                val projection = panel.addComponent<ScreenProjection>()
                click()
                assertFalse(screen.interactive)
                assertFalse(screen.freeCursor)
                assertTrue(sent.isEmpty())
                projection.interactive = true
                click()
                assertTrue(screen.freeCursor)
                assertEquals(button.address, sent.single().widget)
                projection.cursor = CursorMode.UNCHANGED
                click()
                assertFalse(screen.freeCursor)
                assertEquals(2, sent.size)
                projection.cursor = CursorMode.FREE
                projection.interactive = false
                click()
                assertTrue(screen.freeCursor)
                assertEquals(2, sent.size)
                panel.enabled = false
                screen.publish()
                assertFalse(screen.freeCursor)
                assertFalse(screen.interactive)
            }
        }
    }

    @RequiresExtension(SceneObject::class)
    class Choice(path: String, binding: NodeBinding) : NodeScript(path, binding) {
        @Syncable var result = 0
        var secret = "local"
        init { server { onClick { result++ } } }
    }

    @Test
    fun scriptUpdatesRetainTheLocalTreeAndInvalidateStaleClickTokens() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val script = TestNodeProgram(ScriptId("test", "choice.node.kts"), Choice::class, construct = ::Choice)
        try {
            script.publish()
            val id = UUID.randomUUID()
            fun create(context: SceneContext) = Scene(context).apply {
                setExtension(CoroutineScope::class, scope)
                val root = create("cutscene")
                root.addComponent<UiSurface>()
                val button = root.control("button")
                button.attach(NodeScriptRuntime.configuration(script.id.qualified), id)
            }
            create(SceneContext.SERVER).use { server ->
                create(client).use { local ->
                    val widget = server.children.single().children.single()
                    val mirror = local.children.single().children.single()
                    val source = assertIs<Choice>(widget.component(id))
                    val copy = assertIs<Choice>(mirror.component(id))
                    source.secret = "private"
                    SceneScriptSync(server).use { sync ->
                        assertNotNull(sync.drain()).applyTo(local)
                        val inputs = assertNotNull(local.extensionOrNull<SceneWidgetInput>())
                        val first = assertNotNull(inputs.remote(mirror))
                        source.result = 5
                        val delta = assertNotNull(sync.drain())
                        assertNull(delta.subscriptions)
                        delta.applyTo(local)
                        assertSame(copy, mirror.component(id))
                        assertEquals(5, copy.result)
                        assertEquals("local", copy.secret)
                        widget.setComponentEnabled(id, false)
                        assertNotNull(sync.drain()).applyTo(local)
                        assertNull(inputs.remote(mirror))
                        widget.setComponentEnabled(id, true)
                        sync.snapshot().applyTo(local)
                        assertNotEquals(first, assertNotNull(inputs.remote(mirror)))
                    }
                }
            }
        } finally {
            scope.cancel()
            script.close()
        }
    }
}
