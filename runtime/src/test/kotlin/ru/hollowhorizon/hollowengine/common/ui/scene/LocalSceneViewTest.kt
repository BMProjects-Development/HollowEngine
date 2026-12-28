package ru.hollowhorizon.hollowengine.common.ui.scene

import net.minecraft.world.InteractionHand
import org.joml.Vector3f
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.ui.ide.files.bytes
import ru.hollowhorizon.hollowengine.client.render.SceneRenderables
import ru.hollowhorizon.hollowengine.client.render.hasDraws
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.ui.scene.ClientUiSceneView
import ru.hollowhorizon.hollowengine.client.ui.scene.HudPlacementFrame
import ru.hollowhorizon.hollowengine.client.ui.scene.SceneUiHost
import ru.hollowhorizon.hollowengine.client.ui.widgets.viewMatrix
import ru.hollowhorizon.hollowengine.client.vfx.*
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.hud.EngineHudLayers
import ru.hollowhorizon.hollowengine.common.ui.hud.HudLayerRegistry
import ru.hollowhorizon.hollowengine.common.ui.hud.VanillaHudLayers
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanel
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.vfx.VfxEmitterSpec
import kotlin.test.*

class LocalSceneViewTest : UiSceneFixture() {
    @Test
    fun `old view offsets become fixed local positions once and manual cameras stay unchanged`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val screen = scene.create("screen")
            screen.addComponent<UiSurface>()
            val front = screen.create("front").addComponent<UiSceneView>()
            front.cameraPosition = Vec3f.ZERO
            val side = screen.create("side").addComponent<UiSceneView>()
            side.cameraRotation = Vec3f(0f, 90f, 0f)
            side.cameraPosition = Vec3f(1f, 2f, 3f)
            val manual = screen.create("manual").addComponent<UiSceneView>()
            manual.cameraPosition = Vec3f.ZERO
            manual.cameraRotation = Vec3f.ZERO
            val prefab = ScenePrefab.capture(screen)
            for (op in prefab.ops.filterIsInstance<PrefabOp.SetComponent>()) {
                if (op.component.getString("type") != SCENE_VIEW_ID) continue
                op.component.getCompound("data").putBoolean("autoFrame", op.id != manual.componentId)
            }
            val upgraded = ScenePrefab.read(prefab.bytes())
            assertFalse(upgraded.ops.filterIsInstance<PrefabOp.SetComponent>()
                .any { it.component.getCompound("data").contains("autoFrame") })
            val copy = scene.create("copy")
            ScenePrefab.read(upgraded.bytes()).applyTo(copy)
            fun camera(name: String) = assertNotNull(copy.child(name)?.componentOfType<UiSceneView>())
            val center = camera("front").viewMatrix().transformPosition(Vector3f(0f, 1f, 0f))
            assertEquals(0f, center.x, 0.0001f)
            assertEquals(0f, center.y, 0.0001f)
            assertEquals(-3f, center.z, 0.0001f)
            val shifted = camera("side").viewMatrix().transformPosition(Vector3f(0f, 1f, 0f))
            assertEquals(-1f, shifted.x, 0.0001f)
            assertEquals(-2f, shifted.y, 0.0001f)
            assertEquals(-6f, shifted.z, 0.0001f)
            assertEquals(manual.cameraPosition, camera("manual").cameraPosition)
            assertEquals(manual.cameraRotation, camera("manual").cameraRotation)
        }
    }

    @Test
    fun `an older view source becomes one ordinary mount on read`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val screen = scene.create("screen")
            screen.addComponent<UiSurface>()
            val camera = screen.create("view").addComponent<UiSceneView>()
            val prefab = ScenePrefab.capture(screen)
            val op = prefab.ops.filterIsInstance<PrefabOp.SetComponent>().single { it.id == camera.componentId }
            val location = "test:models/character.glb"
            op.component.getCompound("data").putString("source", location)
            val copy = scene.create("copy")
            ScenePrefab.read(prefab.bytes()).applyTo(copy)
            val view = assertNotNull(copy.child("view"))
            assertEquals(location, view.children.single().sceneSource?.location)
            assertSame(view.childScope, view.children.single().scope)
            assertFalse(ScenePrefab.capture(copy).ops.filterIsInstance<PrefabOp.SetComponent>()
                .any { it.component.getCompound("data").contains("source") })
        }
    }

    @Test
    fun `one widget shares its scene across presentations and sibling layers play independently`() {
        val registrations = registerVfxDescriptorsForTest(Mesh::class.java)
        val assets = TestPrefabSource("test_ui_view")
        val character = SceneSource("test_ui_view:character.prefab")
        val replacement = SceneSource("test_ui_view:replacement.prefab")
        assets.register()
        try {
            Scene(SceneContext.SERVER_DATA).use { author ->
                val group = author.create("assembly")
                group.create("part").apply {
                    localTransform.translate(1f, 0f, 0f)
                    addComponent<Mesh>()
                }
                group.create("particles").addComponent<VfxEmitterSpec>()
                assets.files[requireNotNull(ScenePrefabs.parse(character.location))] = ScenePrefab.capture(group)
                assets.files[requireNotNull(ScenePrefabs.parse(replacement.location))] =
                    ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "other")))
            }
            Scene(ClientSceneContext()).use { scene ->
                val screen = scene.create("screen")
                screen.localTransform.translate(11f, 0f, 0f)
                screen.addComponent<UiSurface>()
                fun layer(name: String): ClientUiSceneView {
                    val node = screen.create(name)
                    node.localTransform.translate(180f, 70f, 0f)
                    val view = assertIs<ClientUiSceneView>(node.addComponent<UiSceneView>())
                    node.create("character").setSceneSource(character)
                    return view
                }
                val front = layer("front")
                val back = layer("back")
                val root = assertNotNull(front.prepare(front, 1, 10, 0f))
                assertSame(scene, root.scene)
                val mount = assertNotNull(root.child("character"))
                val part = assertNotNull(mount.child("part"))
                assertEquals(1f, part.worldTransform.m03)
                assertSame(part, screen.resolveAddress(part.address))
                assertNull(screen.calculateBounds())
                assertNotNull(root.calculateBounds(front))
                assertFalse(scene.hasDraws)
                val draws = assertNotNull(front.extensionOrNull(SceneRenderables::class))
                assertTrue(draws.hasDraws)
                assertNull(scene.vfxEffects)
                val effects = assertNotNull(front.extensionOrNull(SceneVfxEffects::class))
                assertTrue(effects.hasDraws)
                val camera = front.viewMatrix()
                part.localTransform.translate(3f, 1f, 0f)
                val particles = assertNotNull(mount.child("particles"))
                particles.setComponentEnabled(assertNotNull(particles.componentOfType<VfxEmitterSpec>()).componentId, false)
                assertSame(root, front.prepare(front, 2, 11, 0f))
                assertEquals(camera, front.viewMatrix())
                assertEquals(front.cameraPosition, effects.camera)
                assertSame(root, front.prepare(front, 2, 12, 0f))
                assertEquals(0.05f, effects.time, 0.0001f)
                val other = assertNotNull(back.prepare(back, 2, 12, 0f))
                assertSame(root.scene, other.scene)
                val backEffects = assertNotNull(back.extensionOrNull(SceneVfxEffects::class))
                assertNotSame(effects, backEffects)
                root.setComponentEnabled(front.componentId, false)
                assertFalse(draws.hasDraws)
                assertFalse(scene.hasDraws)
                assertNull(front.prepare(front, 3, 13, 0f))
                root.setComponentEnabled(front.componentId, true)
                assertTrue(draws.hasDraws)
                assertSame(root, front.prepare(front, 4, 14, 0f))
                val emitter = screen.scene.create("world").create("emitter")
                val spec = emitter.addComponent<VfxEmitterSpec>()
                emitter.setComponentEnabled(spec.componentId, false)
                emitter.create("mesh").addComponent<Mesh>()
                assertFalse(scene.hasDraws)
                emitter.setComponentEnabled(spec.componentId, true)
                assertTrue(scene.hasDraws)
                emitter.reparent(root)
                assertFalse(scene.hasDraws)
                mount.setSceneSource(replacement)
                assertNotNull(mount.child("other"))
                assertNull(mount.child("part"))
                assertTrue(draws.hasDraws)
                root.setComponentEnabled(front.componentId, false)
                assertFalse(draws.hasDraws)
                root.setComponentEnabled(front.componentId, true)
                assertTrue(draws.hasDraws)
                emitter.remove()
                assertFalse(draws.hasDraws)
                mount.remove()
                assertNull(front.prepare(front, 5, 15, 0f))
                root.remove()
                assertTrue(effects.isClosed)
                assertFalse(backEffects.isClosed)
                screen.remove()
                assertTrue(backEffects.isClosed)
            }
        } finally {
            assets.unregister()
            registrations.asReversed().forEach { it.close() }
        }
    }

    @Test
    fun `a nested terminal uses its own surface and cannot recursively draw the outer view`() {
        Scene(ClientSceneContext()).use { scene ->
            val display = scene.create("display")
            display.addComponent<UiSurface>()
            val outer = assertIs<ClientUiSceneView>(display.create("outer").addComponent<UiSceneView>())
            val terminal = outer.sceneObject!!.create("terminal")
            terminal.addComponent<UiSurface>()
            val inner = terminal.create("inner")
            val view = assertIs<ClientUiSceneView>(inner.addComponent<UiSceneView>())
            assertSame(terminal, UiHierarchy.surfaceOf(inner))
            assertSame(view, inner.create("mesh").scope)
            var draws = 0
            outer.render {
                view.render {
                    draws++
                    outer.render { fail("recursive draw") }
                }
            }
            assertEquals(1, draws)
        }
    }

    @Test
    fun `the camera pose is local and faces negative Z after a prefab round trip`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val screen = scene.create("screen")
            screen.addComponent<UiSurface>()
            val view = screen.create("view")
            val asset = SceneSource("test:models/character.glb")
            view.attach(UiSceneView(cameraPosition = Vec3f(2f, 0f, 0f), cameraRotation = Vec3f(0f, 90f, 0f)))
            view.create("content").setSceneSource(asset)
            val copy = scene.create("copy")
            ScenePrefab.capture(screen).applyTo(copy)
            val restored = assertNotNull(copy.child("view"))
            val camera = assertNotNull(restored.componentOfType<UiSceneView>())
            val center = camera.viewMatrix().transformPosition(Vector3f())
            assertEquals(0f, center.x, 0.0001f)
            assertEquals(-2f, center.z, 0.0001f)
            assertEquals(asset, restored.child("content")?.sceneSource)
            val packet = assertNotNull(SceneComponentData.encode(camera, true, syncOnly = true))
            camera.fov = 70f
            assertTrue(SceneComponentData.set(restored, camera.componentId, packet, syncOnly = true))
            assertEquals(50f, camera.fov)
        }
    }

    @Test
    fun `legacy projection data resolves to a panel with explicit source taking precedence`() {
        val tag = assertNotNull(SceneComponentData.encode(UiPanel(width = 3f, doubleSided = true), true))
        tag.putString("type", "hollowengine:ui/world_projection")
        tag.getCompound("data").remove("panel")
        val panel = assertIs<UiPanel>(SceneComponentData.readPrefab(tag).data)
        assertTrue(panel.doubleSided)
        assertEquals(3f, panel.width)
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val display = scene.create("display")
            val local = display.addComponent<UiSurface>()
            display.attach(panel)
            assertSame(local, panel.resolveSurface())
            panel.panel = "test:panel"
            assertTrue(panel.usesScript)
            val other = scene.create("other")
            val remote = other.addComponent<UiSurface>()
            panel.source = remote
            assertFalse(panel.usesScript)
            assertSame(remote, panel.resolveSurface())
            other.remove()
            assertFalse(panel.usesScript)
            assertNull(panel.resolveSurface())
            panel.source = null
            assertTrue(panel.usesScript)
        }
    }

    @Test
    fun `hidden layers synchronize and each visible projection releases only its own hands`() {
        val hidden = setOf(EngineHudLayers.OFF_HAND, VanillaHudLayers.EXPERIENCE_BAR)
        val encoded = assertNotNull(SceneComponentData.encode(ScreenProjection(hiddenLayers = hidden), true, syncOnly = true))
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val screen = scene.create("screen")
            val source = screen.addComponent<UiSurface>()
            val projection = screen.addComponent<ScreenProjection>()
            assertTrue(SceneComponentData.set(screen, projection.componentId, encoded, syncOnly = true))
            assertEquals(hidden, projection.hiddenLayers)
            SceneUiHost().use { host ->
                val a = host.show("a", source)
                val b = host.show("b", source)
                a.place(HudPlacementFrame(), projection.hiddenLayers)
                assertFalse(EngineHudLayers.hides(InteractionHand.MAIN_HAND))
                assertTrue(EngineHudLayers.hides(InteractionHand.OFF_HAND))
                b.place(HudPlacementFrame(), setOf(EngineHudLayers.HAND))
                assertTrue(EngineHudLayers.hides(InteractionHand.MAIN_HAND))
                a.place(null)
                assertTrue(EngineHudLayers.hides(InteractionHand.OFF_HAND))
                assertFalse(HudLayerRegistry.isHidden(VanillaHudLayers.EXPERIENCE_BAR))
                b.place(HudPlacementFrame(), hidden)
                assertFalse(EngineHudLayers.hides(InteractionHand.MAIN_HAND))
                a.place(HudPlacementFrame(), hidden)
                b.close()
                assertTrue(HudLayerRegistry.isHidden(EngineHudLayers.OFF_HAND))
            }
            assertFalse(EngineHudLayers.hides(InteractionHand.OFF_HAND))
            assertFalse(HudLayerRegistry.isHidden(VanillaHudLayers.EXPERIENCE_BAR))
        }
    }
}
