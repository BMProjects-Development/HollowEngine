package ru.hollowhorizon.hollowengine.common.ui.scene

import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3f
import org.joml.Vector4f
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanel
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.ui.panels.PanelCadence
import ru.hollowhorizon.hollowengine.client.ui.panels.SceneImageCache
import ru.hollowhorizon.hollowengine.client.ui.panels.SceneImageRequest
import ru.hollowhorizon.hollowengine.client.ui.panels.SceneImageSource
import ru.hollowhorizon.hollowengine.client.ui.scene.HudCamera
import ru.hollowhorizon.hollowengine.client.ui.scene.HudPlacementFrame
import ru.hollowhorizon.hollowengine.client.ui.scene.SceneUiHost
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.px
import ru.hollowhorizon.hollowengine.client.ui.style.UiProps
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterEffect
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.attachments.sync.SceneFieldSync
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanelPicking
import java.util.UUID
import kotlin.test.*

class SceneProjectionUiTest : UiSceneFixture() {
    @Test
    fun `reparenting a spatial branch under a view resets transform inheritance`() {
        val registration = if (ComponentRegistry.ofOrNull(Mesh::class) == null)
            ComponentRegistry.registerAnnotated(Mesh::class.java) else null
        registration.use {
            Scene(SceneContext.SERVER_DATA).use { scene ->
                val host = scene.create("host")
                val display = host.create("screen")
                display.addComponent<UiSurface>()
                val viewport = display.create("view")
                viewport.addComponent<UiSceneView>()
                val model = host.create("model")
                model.create("part").addComponent<Mesh>()
                host.localTransform.translate(3f, 0f, 0f)
                viewport.localTransform.translate(180f, 0f, 0f)
                model.localTransform.translate(2f, 0f, 0f)
                assertEquals(5f, model.worldTransform.m03)
                model.reparent(viewport)
                assertSame(viewport.childScope, model.child("part")!!.scope)
                assertEquals(2f, model.worldTransform.m03)
                model.reparent(host)
                assertNull(model.scope)
                assertEquals(5f, model.worldTransform.m03)
            }
        }
    }

    @Test
    fun `a world panel uses the source aspect ratio and excludes pixel children from its bounds`() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("host")
            val source = root.addComponent<UiSurface> { resolution = SurfaceResolution(400, 200) }
            val label = root.create("text")
            label.addComponent<UiText>()
            label.localTransform.translate(500f, 20f, 0f)
            val panel = scene.create("display")
            panel.localTransform.translate(8f, 3f, 0f)
            val plane = panel.addComponent<UiPanel> { width = 4f }
            plane.source = source
            assertIs<Renderable>(plane)
            val bounds = assertNotNull(panel.calculateBounds())
            assertEquals(4f, bounds.size.x)
            assertEquals(2f, bounds.size.y)
            assertEquals(8f, bounds.center.x)
            assertNull(root.calculateBounds())
            source.resolution = SurfaceResolution(100, 200)
            assertEquals(8f, assertNotNull(panel.calculateBounds()).size.y)
            root.isVisible = false
            assertNull(panel.calculateBounds())
            root.remove()
            panel.addComponent<UiSurface> { resolution = SurfaceResolution(50, 50) }
            assertNull(plane.resolveSurface())
        }
    }

    @Test
    fun `image and filter use the same live source and restore static textures when unlinked`() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val a = scene.create("A")
            val b = scene.create("B")
            val screen = a.addComponent<UiSurface>()
            val source = b.addComponent<UiSurface> { resolution = SurfaceResolution(120, 60) }
            val icon = a.create("icon")
            val image = icon.addComponent<UiImage> { texture = "test:static" }
            image.surface = source
            val filter = icon.addComponent<UiFilter> {
                effect = UiFilterEffect.Shader("test:shader", textures = mapOf("mask" to "test:mask"))
                surfaces = mapOf("mask" to b.address)
            }
            val provider = SceneImageSource { request -> ResourceLocation.parse("test:live/${request.size.width}") }
            SceneUiHost(images = {
                assertSame(source, it)
                provider
            }, onEvent = {}).use { host ->
                val view = host.show("test", screen)
                fun textures(time: Long): Pair<String?, String?> {
                    val frame = host.frame(200f, 100f, -1f, -1f, time)
                    val style = assertNotNull(frame.nodeByIdentifier(requireNotNull(view.nodeId(icon)))).resolvedSnapshot
                    val effect = assertIs<UiFilterEffect.Shader>(style[UiProps.Filter].effects.single())
                    return style[UiProps.Image] to effect.textures["mask"]
                }
                assertEquals("test:live/120" to "test:live/120", textures(0))
                source.resolution = SurfaceResolution(256, 64)
                assertEquals("test:live/256" to "test:live/256", textures(1_000_000_000))
                image.surface = null
                filter.surfaces = emptyMap()
                assertEquals("test:static" to "test:mask", textures(2_000_000_000))
            }
        }
    }

    @Test
    fun `mesh source is remapped with the prefab and survives network encoding`() {
        val registration = if (ComponentRegistry.ofOrNull(Mesh::class) == null)
            ComponentRegistry.registerAnnotated(Mesh::class.java) else null
        registration.use {
            Scene(SceneContext.SERVER_DATA).use { scene ->
                val base = scene.create("base")
                val source = base.create("display").addComponent<UiSurface>()
                base.addComponent<Mesh>().surface = source
                val copy = scene.create("copy")
                ScenePrefab.capture(base).applyTo(copy)
                val mesh = assertNotNull(copy.componentOfType<Mesh>())
                val restored = assertNotNull(copy.child("display")?.componentOfType<UiSurface>())
                assertSame(restored, mesh.surface)
                val network = assertNotNull(SceneComponentData.encode(mesh, true, syncOnly = true))
                mesh.surface = null
                assertTrue(SceneComponentData.set(copy, mesh.componentId, network, syncOnly = true))
                assertSame(restored, mesh.surface)
            }
        }
    }

    @Test
    fun `projected panels retain their presentation without reusing pixels from a different camera`() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val surface = scene.create("A").addComponent<UiSurface>()
            val request = SceneImageRequest(SurfaceResolution(80, 40))
            var created = 0
            var closed = 0
            var draws = 0
            val cache = SceneImageCache { _, _ ->
                created++
                AutoCloseable { closed++ }
            }
            fun image(frame: Long, shared: Boolean) = cache.request(surface, request, null, frame, shared) {
                ResourceLocation.parse("test:panel/${++draws}")
            }
            assertNotEquals(image(1, false), image(1, false))
            cache.finishFrame(1)
            assertEquals(0, closed)
            val flat = image(2, true)
            assertNotEquals(flat, image(2, false))
            assertEquals(flat, image(2, true))
            assertEquals(1, created)
            cache.finishFrame(3)
            assertEquals(1, closed)
        }
    }

    @Test
    fun `image cache shares within a frame isolates viewers and holds old sizes until the last read`() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val surface = scene.create("A").addComponent<UiSurface>()
            var live = 0
            var draws = 0
            val cache = SceneImageCache { _, _ ->
                live++
                AutoCloseable { live-- }
            }
            val request = SceneImageRequest(SurfaceResolution(80, 40))
            val viewer = UUID.randomUUID()
            fun read(frame: Long, size: SceneImageRequest = request, who: UUID = viewer) =
                cache.request(surface, size, who, frame) {
                    assertNull(cache.request(surface, request.copy(scale = 3), who, frame) { error("Cycle") })
                    ResourceLocation.parse("test:image/${++draws}")
                }
            assertNull(read(1, SceneImageRequest(SurfaceResolution(0, 40))))
            assertEquals(read(1), read(1))
            assertNotEquals(read(1), read(1, who = UUID.randomUUID()))
            assertNotEquals(read(1), read(1, request.copy(scale = 2)))
            assertEquals(3, draws)
            cache.finishFrame(1)
            read(2, SceneImageRequest(SurfaceResolution(160, 40)))
            assertEquals(4, live)
            cache.finishFrame(2)
            assertEquals(1, live)
            requireNotNull(surface.sceneObject).remove()
            cache.finishFrame(2)
            assertEquals(0, live)
        }
    }

    @Test
    fun `picking inverts scale and rotation and mirrors the back face`() {
        val plane = Matrix4f().rotateY(0.7f).scale(4f, 2f, 1f)
        fun hit(z: Float, x: Float = 0.25f, captured: Boolean = false): Pair<Double, Pair<Float, Float>>? {
            val p = plane.transformPosition(Vector3f(x, -0.25f, z))
            val d = plane.transformDirection(Vector3f(0f, 0f, -z))
            return UiPanelPicking.hitOf(plane, p.x.toDouble(), p.y.toDouble(), p.z.toDouble(), d, true, captured)
        }
        val front = assertNotNull(hit(2f))
        val back = assertNotNull(hit(-2f))
        assertEquals(2.0, front.first, 0.00001)
        assertEquals(0.75f, front.second.first, 0.00001f)
        assertEquals(0.25f, back.second.first, 0.00001f)
        assertEquals(0.75f, back.second.second, 0.00001f)
        assertNull(hit(2f, 1f))
        assertTrue(assertNotNull(hit(2f, 1f, true)).second.first > 1f)
        assertNull(UiPanelPicking.hitOf(Matrix4f().scale(0f), 0.0, 0.0, 1.0, Vector3f(0f, 0f, -1f)))
    }

    @Test
    fun `reflection keeps picking on the visible pixel and views test their own frustum`() {
        val reflected = Matrix4f().scale(-2f, 1f, 1f)
        val hit = assertNotNull(UiPanelPicking.hitOf(reflected, 0.5, 0.0, 1.0, Vector3f(0f, 0f, -1f)))
        assertEquals(0.25f, hit.second.first)
        assertTrue(HudCamera.inView(Matrix4f(), Matrix4f(), reflected))
        assertFalse(HudCamera.inView(Matrix4f(), Matrix4f().translation(2f, 0f, 0f), reflected))
    }

    @Test
    fun `markers use the camera orientation and preserve sub-block offsets far from the world origin`() {
        val camera = HudCamera()
        val eye = Vec3(20_000_000.0, 64.0, -20_000_000.0)
        val orientation = Quaternionf().rotationYXZ(2.8f, -0.3f, 0.1f)
        val projection = Matrix4f().setPerspective(1.2f, 2f, 0.05f, 200f)
        val ahead = orientation.transform(Vector3f(0f, 0f, -3f))
        val point = eye.add(ahead.x.toDouble(), ahead.y.toDouble(), ahead.z.toDouble())
        camera.capture(eye, orientation, projection)
        val clip = assertNotNull(camera.clip(point))
        assertTrue(HudCamera.inside(clip))
        val rect = assertNotNull(HudCamera.marker(clip, 200f, 100f, SurfaceResolution(40, 20), false, 0f))
        assertEquals(80f, rect.x, 0.001f)
        assertEquals(40f, rect.y, 0.001f)
        camera.capture(eye, Quaternionf(), projection)
        assertFalse(HudCamera.inside(assertNotNull(camera.clip(point))))
    }

    @Test
    fun `marker stays on the same edge across the eye plane and reserves its entire rectangle`() {
        fun place(w: Float, clamp: Boolean) = HudCamera.marker(
            Vector4f(0.75f, 0f, 0f, w), 200f, 100f, SurfaceResolution(40, 20), clamp, 5f,
        )
        assertNull(place(-1f, false))
        val right = UiRect(155f, 40f, 40f, 20f)
        assertEquals(right, place(0.1f, true))
        assertEquals(right, place(0f, true))
        assertEquals(right, place(-1f, true))
        assertEquals(UiRect(117.5f, 40f, 40f, 20f), place(2f, false))
    }

    @Test
    fun `marker translation also moves its clip and hit region`() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            SceneUiHost().use { host ->
                val root = scene.create("A")
                val source = root.addComponent<UiSurface> { resolution = SurfaceResolution(80, 30) }
                val button = root.create("action")
                button.attach(UiButton("press"))
                button.attach(UiAction())
                button.addComponent<UiSize> {
                    SceneStyleModifiers.write(this, UiProps.Width, 80.px)
                    SceneStyleModifiers.write(this, UiProps.Height, 30.px)
                }
                val mount = host.show("marker", source, interactive = true)
                mount.place(HudPlacementFrame(UiRect(180f, 20f, 80f, 30f)))
                val frame = host.frame(320f, 180f, 190f, 25f, 0L)
                assertNull(frame.hitTest(20f, 10f))
                assertEquals(mount.nodeId(button), frame.hitTest(190f, 25f)?.node?.id)
                mount.place(HudPlacementFrame())
                val scaled = host.frame(320f, 180f, 290f, 90f, 8_000_000L)
                assertEquals(mount.nodeId(button), scaled.hitTest(290f, 90f)?.node?.id)
                assertNull(scaled.hitTest(290f, 10f))
                mount.place(null)
                assertNull(host.frame(320f, 180f, 190f, 25f, 16_000_000L).hitTest(190f, 25f))
            }
        }
    }

    @Test
    fun `image references reject a cycle through a filter before changing the binding`() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val a = scene.create("A")
            val b = scene.create("B")
            val surface = a.addComponent<UiSurface>()
            val other = b.addComponent<UiSurface>()
            val image = a.create("image").addComponent<UiImage>()
            val target = b.create("box")
            target.addComponent<UiBox>()
            val filter = target.addComponent<UiFilter>()
            assertFailsWith<IllegalArgumentException> { image.surface = surface }
            image.surface = other
            val error = assertFailsWith<IllegalArgumentException> {
                filter.surfaces = mapOf("mask" to a.address)
            }
            assertTrue(error.message.orEmpty().contains("B -> A -> B"))
            assertTrue(filter.surfaces.isEmpty())
            image.surface = null
            filter.surfaces = mapOf("mask" to a.address)
            assertFailsWith<IllegalArgumentException> { image.surface = other }
            assertNull(image.surface)
        }
    }

    @Test
    fun `cadence shares one step per frame and bypasses the limit for input`() {
        val cadence = PanelCadence()
        assertTrue(cadence.due(1, 0, 10f))
        assertFalse(cadence.due(1, 120_000_000, 10f))
        assertFalse(cadence.due(2, 20_000_000, 10f))
        cadence.invalidate()
        assertTrue(cadence.due(3, 21_000_000, 10f))
        assertFalse(cadence.due(4, 101_000_000, 10f))
        assertTrue(cadence.due(5, 121_000_000, 10f))
    }

    @Test
    fun `viewer allowlist survives prefab loading independently from distance fade`() {
        val viewer = UUID.randomUUID()
        val owner = UUID.randomUUID()
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("source")
            root.addComponent<ScreenProjection> {
                audience = SurfaceAudience.Viewers(setOf(viewer))
                influence = ViewInfluence(10f, 5f)
            }
            val copy = scene.create("copy")
            ScenePrefab.capture(root).applyTo(copy)
            val projected = assertNotNull(copy.componentOfType<ScreenProjection>())
            assertTrue(projected.accepts(owner, viewer))
            assertFalse(projected.accepts(owner, owner))
            assertEquals(0.5f, projected.influence.weight(7.5))
            assertEquals(0f, projected.influence.weight(11.0))
            assertEquals(1f, ViewInfluence(5f, 5f).weight(5.0))
            assertEquals(0f, ViewInfluence(5f, 5f).weight(5.01))
        }
    }

    @Test
    fun widgetSubscriptionsTravelWithComponentChanges() {
        Scene(SceneContext.SERVER).use { server ->
            val root = server.create("panel")
            root.addComponent<UiSurface>()
            val node = root.create("button")
            val widget = node.addComponent<UiButton>()
            val queue = SceneFieldSync()
            server.onChanged.register { queue.record(it) }
            Scene(SceneContext.CLIENT_DATA).use { client ->
                val mirror = client.create("panel")
                queue.baseline(root).applyTo(mirror)
                val button = assertNotNull(mirror.child("button"))
                widget.listenForClick {}.use {
                    val change = assertNotNull(queue.drain(root))
                    assertNull(change.nodes)
                    change.applyTo(mirror)
                    val token = assertNotNull(server.extensionOrNull<SceneWidgetInput>()?.token(node))
                    assertEquals(token, client.extensionOrNull<SceneWidgetInput>()?.remote(button))
                }
                assertNotNull(queue.drain(root)).applyTo(mirror)
                assertNull(client.extensionOrNull<SceneWidgetInput>()?.remote(button))
            }
        }
    }

    @Test
    fun `widget click permissions expire when a listener is replaced`() {
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("panel")
            val source = root.addComponent<UiSurface>()
            val projection = root.addComponent<UiPanel> { interactive = true }
            val node = root.create("button")
            val widget = node.addComponent<UiButton>()
            val first = widget.listenForClick {}
            val inputs = assertNotNull(scene.extensionOrNull<SceneWidgetInput>())
            fun packet(token: UUID) = SceneUiRequest(
                root.address, projection.componentId, source.componentId,
                node.address, widget.componentId, widgetClickAction(token), CompoundTag(),
            )
            val original = packet(assertNotNull(inputs.token(node)))
            assertSame(node, original.validatedWidget(projection, source))
            first.close()
            assertNull(original.validatedWidget(projection, source))
            widget.listenForClick {}.use {
                assertNull(original.validatedWidget(projection, source))
                val next = packet(assertNotNull(inputs.token(node)))
                assertSame(node, next.validatedWidget(projection, source))
                node.enabled = false
                assertNull(next.validatedWidget(projection, source))
            }
            assertNull(inputs.token(node))
        }
    }

    @Test
    fun `server event requires the exact active projection surface and action`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val root = scene.create("panel")
            val source = root.addComponent<UiSurface>()
            val projection = root.addComponent<UiPanel> { interactive = true }
            val node = root.create("button")
            node.addComponent<UiButton>()
            val action = node.addComponent<UiAction> {
                this.action = SurfaceAction.EVENT
                event = "test:open"
                server = true
            }
            fun resolve(id: UUID = projection.componentId, body: CompoundTag = CompoundTag()) =
                SceneUiRequest(root.address, id, source.componentId,
                    node.address, action.componentId, "test:open", body).validatedWidget(projection, source)
            assertSame(node, resolve())
            assertNull(resolve(UUID.randomUUID()))
            assertNull(resolve(body = CompoundTag().apply { putString("field", "arbitrary") }))
            action.server = false
            assertNull(resolve())
            action.server = true
            root.setComponentEnabled(projection.componentId, false)
            assertNull(resolve())
            root.setComponentEnabled(projection.componentId, true)
            node.detach(action.componentId)
            assertNull(resolve())
        }
    }
}
