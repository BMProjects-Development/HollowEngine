package ru.hollowhorizon.hollowengine.common.ui.scene

import net.minecraft.resources.ResourceLocation
import org.junit.jupiter.api.Test
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.scene.SceneUiHost
import ru.hollowhorizon.hollowengine.client.ui.scene.UiHudHost
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterEffect
import ru.hollowhorizon.hollowengine.client.ui.style.UiImageFit
import ru.hollowhorizon.hollowengine.client.ui.style.UiProps
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.HudPlacement
import ru.hollowhorizon.hollowengine.common.ui.UiData
import ru.hollowhorizon.hollowengine.common.scripting.ui.UiOverlayBuilder
import ru.hollowhorizon.hollowengine.common.ui.UiDefinitionRegistry
import ru.hollowhorizon.hollowengine.common.ui.UiPanelBuilder
import ru.hollowhorizon.hollowengine.common.ui.hud.HudLayerRegistry
import ru.hollowhorizon.hollowengine.common.ui.hud.VanillaHudLayers
import ru.hollowhorizon.hollowengine.common.ui.send
import kotlin.test.*

class SceneUiHostTest : UiSceneFixture() {
    private var time = 0L
    private fun SceneUiHost.draw() = frame(320f, 180f, 10f, 10f, time.also { time += 16_000_000L })

    @Test
    fun `overlapping scene views composite each texture in UI layer order`() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("display")
            val surface = root.addComponent<UiSurface>()
            fun add(name: String, layer: Int) = root.create(name).apply {
                attach(UiSceneView(SceneSource("test:$name.prefab")))
                addComponent<UiSize>().apply {
                    SceneStyleModifiers.write(this, UiProps.Width, 90.px)
                    SceneStyleModifiers.write(this, UiProps.Height, 60.px)
                }
                SceneStyleModifiers.write(addComponent<UiLayer>(), UiProps.Layer, layer)
            }
            val character = add("character", 2)
            val particles = add("particles", 1)
            SceneUiHost().use { host ->
                val mount = host.show("display", surface)
                val frame = host.draw()
                val commands = UiCommandRenderer().collect(frame.root, frame.layout)
                val order = commands.mapNotNull { command ->
                    when (command) {
                        is DrawCanvasGlCommand -> "draw ${command.node.id}"
                        is DrawRawTextureCommand -> "texture ${command.node.id}"
                        else -> null
                    }
                }
                val back = assertNotNull(mount.nodeId(particles))
                val front = assertNotNull(mount.nodeId(character))
                assertEquals(listOf("draw $back", "texture $back", "draw $front", "texture $front"), order)
            }
        }
    }

    @Test
    fun `a scene view participates in layout as a leaf widget`() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("display")
            val surface = root.addComponent<UiSurface>()
            val view = root.create("view")
            val widget = view.addComponent<UiSceneView>()
            view.addComponent<UiSize>().apply {
                SceneStyleModifiers.write(this, UiProps.Width, 90.px)
                SceneStyleModifiers.write(this, UiProps.Height, 60.px)
            }
            assertFailsWith<IllegalArgumentException> { view.create("part") }
            SceneUiHost().use { host ->
                val mount = host.show("display", surface)
                val frame = host.draw()
                val id = assertNotNull(mount.nodeId(view))
                val node = assertNotNull(frame.nodeByIdentifier(id))
                assertEquals(90.px, node.resolvedSnapshot[UiProps.Width])
                view.setComponentEnabled(widget.componentId, false)
                assertNull(host.draw().nodeByIdentifier(id))
                view.setComponentEnabled(widget.componentId, true)
                val restored = host.draw()
                assertNotNull(restored.nodeByIdentifier(assertNotNull(mount.nodeId(view))))
            }
        }
    }

    private fun SceneObject.control(name: String): SceneObject = create(name).also { control ->
        control.attach(UiButton(name))
        control.addComponent<UiSize>().apply {
            SceneStyleModifiers.write(this, UiProps.Width, 100.px)
            SceneStyleModifiers.write(this, UiProps.Height, 32.px)
        }
        SceneStyleModifiers.write(control.addComponent<UiFocus>(), UiProps.Focusable, true)
        control.attach(UiAction(SurfaceAction.EVENT, name))
    }

    @Test
    fun `script and prefab share their HUD slot focus layer order and independent exit states`() {
        val hud = UiHudHost()
        val clicks = mutableListOf<String>()
        val hotbar = VanillaHudLayers.HOTBAR
        val script = UiOverlayBuilder(ResourceLocation.parse("test:above")).apply {
            anchor(after("hotbar"))
            layer = 3
            interactive()
            exitDuration = 150
            content {
                Box(
                    id = "target",
                    modifier = Modifier.size(100.px, 32.px).focus().onClick { clicks.add("overlay") },
                )
            }
        }.build()
        ClientSceneContext.registerSystem(ScreenProjection::class) { hud }.use {
            Scene(ClientSceneContext()).use { scene ->
                val root = scene.create("hud")
                root.addComponent<UiSurface>()
                val button = root.control("button")
                val projection = root.addComponent<ScreenProjection> {
                    interactive = true
                    hudLayer = "hotbar"
                    layer = 5
                }
                val overlay = hud.overlays.mount(script, null, UiData())
                fun output() = assertNotNull(hud.output(hotbar, HudPlacement.AFTER))
                val host = output().host
                val frame = host.draw()
                val buttonId = requireNotNull(output().views.values.single().nodeId(button))
                val original = assertNotNull(frame.nodeByIdentifier(buttonId))
                assertSame(original, frame.hitTest(5f, 5f)?.node)
                projection.layer = 1
                assertSame(host, output().host)
                val top = assertNotNull(host.draw().hitTest(5f, 5f)?.node)
                assertEquals("target", top.id)
                host.runtime.mouseClicked(5f, 5f, 0)
                host.runtime.mouseReleased(5f, 5f, 0)
                assertEquals(listOf("overlay"), clicks)
                assertEquals("${overlay.rootId}/target", host.runtime.focusedKey)
                hud.overlays.beginExit(overlay)
                assertNull(host.runtime.focusedKey)
                assertSame(original, output().host.draw().hitTest(5f, 5f)?.node)
                assertTrue(top.hasEffectiveState(UiState.CLOSING))
                assertFalse(original.hasEffectiveState(UiState.CLOSING))
                hud.overlays.finishExits(Long.MAX_VALUE)
                assertSame(original, output().host.draw().nodeByIdentifier(buttonId))
                assertFalse(hud.overlays.isShown(script.id))
            }
        }
    }

    @Test
    fun `script-only HUD keeps its document on replacement and ignores stale exits`() {
        val hud = UiHudHost()
        val definition = UiOverlayBuilder(ResourceLocation.parse("test:only")).apply {
            anchor(afterHud())
            content {
                Box(id = "decorative", modifier = Modifier.size(80.px, 40.px).focus())
            }
        }.build()
        val document = UiData()
        val first = hud.overlays.mount(definition, 1, document)
        fun output() = hud.output(null, HudPlacement.AFTER)
        val host = assertNotNull(output()).host
        assertNull(host.draw().hitTest(5f, 5f))
        val replacement = hud.overlays.mount(definition, 2, document)
        hud.overlays.beginExit(first)
        assertSame(host, output()?.host)
        assertSame(document, output()?.scripts?.single()?.data)
        assertEquals(2, output()?.scripts?.single()?.sessionId)
        hud.overlays.beginExit(replacement)
        assertNull(output())
    }

    @Test
    fun `closing a repeated script panel finishes only its own gesture without clicking`() {
        val events = mutableListOf<String>()
        val location = ResourceLocation.parse("test:repeated")
        val panel = UiPanelBuilder(location).apply {
            content {
                Box(
                    id = "shared",
                    modifier = Modifier.size(60.px, 30.px).focus().input(draggable = true)
                        .onClick { events.add("click") }.onRelease { events.add("released ${it.button}") }
                        .onUnfocus { events.add("unfocused") },
                )
            }
        }.build()
        UiDefinitionRegistry.register(panel)
        try {
            Scene(SceneContext.CLIENT_DATA).use { scene ->
                SceneUiHost().use { host ->
                    val root = scene.create("host")
                    val surface = root.addComponent<UiSurface>()
                    val script = root.create("script")
                    script.attach(UiScriptPanel(location.toString()))
                    val a = host.show("one", surface, interactive = true)
                    val b = host.show("two", surface, layer = 1, interactive = true)
                    host.draw()
                    host.runtime.mouseClicked(10f, 10f, 1)
                    assertEquals("${b.nodeId(script)}/shared", host.runtime.focusedKey)
                    b.close()
                    assertEquals(listOf("released 1", "unfocused"), events)
                    assertNull(host.runtime.focusedKey)
                    host.draw()
                    host.runtime.mouseClicked(10f, 10f, 0)
                    assertEquals("${a.nodeId(script)}/shared", host.runtime.focusedKey)
                }
            }
        } finally {
            UiDefinitionRegistry.unregister(panel)
        }
    }

    @Test
    fun `script panel follows reload and sends through the local presentation`() {
        val location = ResourceLocation.parse("test:scene_host")
        val received = mutableListOf<String>()
        fun panel(name: String) = UiPanelBuilder(location).apply {
            content {
                Box(id = name, modifier = Modifier.size(60.px, 30.px).input(clickable = true).onClick {
                    send { putString("action", name) }
                }) {}
            }
        }.build()

        val first = panel("one")
        val second = panel("two")
        try {
            Scene(SceneContext.CLIENT_DATA).use { scene ->
                SceneUiHost { received.add(it.presentation + "/" + it.payload.getString("action")) }.use { host ->
                    val root = scene.create("host")
                    val source = root.addComponent<UiSurface>()
                    root.create("script").attach(UiScriptPanel(location.toString()))
                    host.show("test", source, interactive = true)
                    assertNull(host.draw().hitTest(10f, 10f))
                    UiDefinitionRegistry.register(first)
                    assertEquals("one", host.draw().hitTest(10f, 10f)?.node?.id)
                    host.runtime.mouseClicked(10f, 10f, 0)
                    UiDefinitionRegistry.register(second)
                    assertEquals("two", host.draw().hitTest(10f, 10f)?.node?.id)
                    host.runtime.mouseClicked(10f, 10f, 0)
                    assertEquals(listOf("test/one", "test/two"), received)
                    UiDefinitionRegistry.unregister(second)
                    assertNull(host.draw().hitTest(10f, 10f))
                }
            }
        } finally {
            UiDefinitionRegistry.unregister(first)
            UiDefinitionRegistry.unregister(second)
        }
    }

    @Test
    fun `repeated filters are ordered within separate foreground and backdrop chains`() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            SceneUiHost().use { host ->
                val root = scene.create("panel")
                val mount = host.show("filters", root.addComponent<UiSurface>())
                val box = root.create("box")
                box.attach(UiBox())
                val gray = UiFilterEffect.Grayscale(0.7f)
                val blur = UiFilterEffect.Blur(3f)
                box.attach(UiFilter(gray, order = 3))
                box.attach(UiFilter(gray, backdrop = true))
                box.attach(UiFilter(blur, order = 1))
                val frame = host.draw()
                val style = assertNotNull(frame.nodeByIdentifier(requireNotNull(mount.nodeId(box)))).resolvedSnapshot
                assertEquals(listOf(blur, gray), style[UiProps.Filter].effects)
                assertEquals(listOf(gray), style[UiProps.BackdropFilter].effects)
            }
        }
    }

    @Test
    fun `owner projections share a HUD slot and move with their declared insertion point`() {
        val system = UiHudHost()
        ClientSceneContext.registerSystem(ScreenProjection::class) { system }.use {
            Scene(ClientSceneContext()).use { scene ->
                val a = scene.create("A")
                val b = scene.create("B")
                val first = a.addComponent<ScreenProjection> { interactive = true }
                assertNull(system.output(null, HudPlacement.AFTER))
                val source = a.addComponent<UiSurface>()
                val widget = a.control("first")
                b.addComponent<UiSurface>()
                b.control("second")
                val second = b.addComponent<ScreenProjection> { interactive = true }
                val output = requireNotNull(system.output(null, HudPlacement.AFTER))
                assertEquals(2, output.views.size)
                val left = requireNotNull(output.views.values.firstOrNull { it.source === source })
                first.layer = 5
                assertSame(output, system.output(null, HudPlacement.AFTER))
                val frame = output.host.draw()
                assertEquals(left.nodeId(widget), frame.hitTest(10f, 10f)?.node?.id)
                val id = second.hudId
                try {
                    HudLayerRegistry.hide(id, "story")
                    HudLayerRegistry.hide(id, "menu")
                    assertSame(left, system.output(null, HudPlacement.AFTER)?.views?.values?.single())
                    HudLayerRegistry.show(id, "story")
                    assertSame(left, system.output(null, HudPlacement.AFTER)?.views?.values?.single())
                } finally {
                    HudLayerRegistry.show(id, "story")
                    HudLayerRegistry.show(id, "menu")
                }
                assertEquals(2, system.output(null, HudPlacement.AFTER)?.views?.size)
                second.hudLayer = "hotbar"
                second.placement = HudPlacement.BEFORE
                assertNotNull(system.output(VanillaHudLayers.HOTBAR, HudPlacement.BEFORE))
                assertSame(left, output.views.values.single())
                a.setComponentEnabled(source.componentId, false)
                assertNull(system.output(null, HudPlacement.AFTER))
                a.setComponentEnabled(source.componentId, true)
                assertNotNull(system.output(null, HudPlacement.AFTER))
                a.detach(first.componentId)
                b.remove()
                assertNull(system.output(null, HudPlacement.AFTER))
                assertNull(system.output(VanillaHudLayers.HOTBAR, HudPlacement.BEFORE))
            }
        }
    }

    @Test
    fun `a fixed logical surface centers its hit area and updates on resize`() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            SceneUiHost().use { host ->
                val root = scene.create("panel")
                val surface = root.addComponent<UiSurface> { resolution = SurfaceResolution(180, 180) }
                val button = root.control("centered")
                val mount = host.show("test", surface, interactive = true)
                val fit = host.draw()
                assertNull(fit.hitTest(10f, 10f))
                assertEquals(mount.nodeId(button), fit.hitTest(80f, 10f)?.node?.id)
                surface.fit = UiImageFit.STRETCH
                val stretched = host.draw()
                assertNotNull(stretched.hitTest(150f, 10f))
                assertNull(stretched.hitTest(215f, 10f))
                val small = host.frame(90f, 90f, 0f, 0f, time)
                assertNotNull(small.hitTest(45f, 10f))
                assertNull(small.hitTest(55f, 10f))
            }
        }
    }

    @Test
    fun `prefabs share layer ordering but closing one preserves the other's focus and identity`() {
        fun prefab(label: String, childLayer: Int) = Scene(SceneContext.SERVER_DATA).use { author ->
            val root = author.create("root")
            root.addComponent<UiSurface>()
            val control = root.control(label)
            SceneStyleModifiers.write(control.addComponent<UiLayer>(), UiProps.Layer, childLayer)
            ScenePrefab.capture(root)
        }

        val events = mutableListOf<String>()
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            SceneUiHost { events += it.name }.use { host ->
                val lower = scene.create("lower")
                val upper = scene.create("upper")
                prefab("first", 50).applyTo(lower)
                prefab("second", 0).applyTo(upper)
                val a = requireNotNull(lower.componentOfType<UiSurface>())
                val b = requireNotNull(upper.componentOfType<UiSurface>())
                val first = requireNotNull(lower.child("first"))
                val second = requireNotNull(upper.child("second"))
                val top = host.show("a", b, layer = 2, interactive = true)
                val bottom = host.show("z", a, layer = 1, interactive = true)
                val before = host.draw()
                val original = assertNotNull(before.nodeByIdentifier(requireNotNull(bottom.nodeId(first))))
                assertEquals(top.nodeId(second), before.hitTest(10f, 10f)?.node?.id)
                host.runtime.mouseClicked(10f, 10f, 0)
                host.runtime.mouseReleased(10f, 10f, 0)
                assertEquals(listOf("second"), events)
                assertSame(top, host.show("a", b, layer = 2, interactive = false))
                assertEquals(original.id, host.draw().hitTest(10f, 10f)?.node?.id)
                assertTrue(host.runtime.keyPressed(GLFW.GLFW_KEY_TAB, 0, 0))
                assertEquals(original.id, host.runtime.focusedKey)
                assertTrue(host.runtime.keyPressed(GLFW.GLFW_KEY_TAB, 0, GLFW.GLFW_MOD_SHIFT))
                assertEquals(original.id, host.runtime.focusedKey)
                host.runtime.mouseClicked(10f, 10f, 0)
                host.runtime.mouseReleased(10f, 10f, 0)
                assertEquals(listOf("second", "first"), events)
                assertEquals(original.id, host.runtime.focusedKey)
                top.close()
                top.close()
                assertSame(original, host.draw().nodeByIdentifier(requireNotNull(original.id)))
                assertEquals(original.id, host.runtime.focusedKey)
                bottom.close()
                assertNull(host.runtime.focusedKey)
                assertNull(host.draw().hitTest(10f, 10f))
            }
        }
    }

    @Test
    fun `actions stay within their surface and changes reach both presentations`() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            SceneUiHost().use { host ->
                val root = scene.create("surface")
                val surface = root.addComponent<UiSurface>()
                val button = root.control("toggle")
                val target = root.create("label")
                target.attach(UiText("visible"))
                val action = requireNotNull(button.componentOfType<UiAction>())
                action.action = SurfaceAction.TOGGLE
                action.target = target
                val a = host.show("main", surface, interactive = true)
                val b = host.show("mirror", surface, layer = 3)
                host.draw()
                assertNotEquals(a.nodeId(target), b.nodeId(target))
                host.runtime.mouseClicked(10f, 10f, 0)
                host.draw()
                assertFalse(target.enabled)
                assertNull(a.nodeId(target))
                assertNull(b.nodeId(target))
                host.runtime.mouseClicked(10f, 10f, 0)
                host.draw()
                assertTrue(target.enabled)
                assertNotNull(a.nodeId(target))
                val other = scene.create("other")
                other.attach(UiSurface())
                val outside = other.control("outside")
                action.target = outside
                host.draw()
                host.runtime.mouseClicked(10f, 10f, 0)
                assertTrue(outside.enabled)
            }
        }
    }

    @Test
    fun `pose field and hierarchy updates are visible in the next frame`() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            SceneUiHost().use { host ->
                val root = scene.create("root")
                val source = root.addComponent<UiSurface>()
                val mount = host.show("hud", source, interactive = true)
                host.draw()
                val button = root.control("move")
                assertNotNull(host.draw().hitTest(10f, 10f))
                button.localTransform.translate(120f, 0f, 0f)
                val next = host.draw()
                assertNull(next.hitTest(10f, 10f))
                assertEquals(mount.nodeId(button), next.hitTest(130f, 10f)?.node?.id)
                SceneStyleModifiers.write(requireNotNull(button.componentOfType<UiSize>()), UiProps.Width, 30.px)
                assertNull(host.draw().hitTest(180f, 10f))
                root.setComponentEnabled(source.componentId, false)
                assertNull(host.draw().hitTest(130f, 10f))
                root.setComponentEnabled(source.componentId, true)
                assertNotNull(host.draw().hitTest(130f, 10f))
                root.remove()
                assertNull(host.draw().hitTest(130f, 10f))
            }
        }
    }
}
