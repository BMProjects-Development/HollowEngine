package ru.hollowhorizon.hollowengine.common.ui.scene

import net.minecraft.world.InteractionHand
import org.joml.Vector3f
import org.junit.jupiter.api.Test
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
    fun `one widget shares its scene across presentations and sibling layers play independently`() {
        val registrations = registerVfxDescriptorsForTest(Mesh::class.java)
        val assets = TestPrefabSource("test_ui_view")
        val character = SceneSource("test_ui_view:character.prefab")
        val replacement = SceneSource("test_ui_view:replacement.prefab")
        ScenePrefabs.register(assets)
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
                    return assertIs<ClientUiSceneView>(node.addComponent<UiSceneView> { source = character })
                }
                val front = layer("front")
                val back = layer("back")
                val root = assertNotNull(front.prepare(front, 1, 10, 0f))
                assertNotSame(scene, root.scene)
                assertEquals(1f, assertNotNull(root.child("part")).worldTransform.m03)
                assertNull(screen.calculateBounds())
                assertNotNull(root.calculateBounds())
                assertFalse(scene.hasDraws)
                assertTrue(root.scene.hasDraws)
                assertNull(scene.vfxEffects)
                val effects = assertNotNull(root.scene.vfxEffects)
                assertTrue(effects.hasDraws)
                assertSame(root, front.prepare(front, 2, 11, 0f))
                assertSame(root, front.prepare(front, 2, 12, 0f))
                assertEquals(0.05f, effects.time, 0.0001f)
                val other = assertNotNull(back.prepare(back, 2, 12, 0f))
                assertNotSame(root.scene, other.scene)
                assertNotSame(effects, other.scene.vfxEffects)
                front.fov = 70f
                assertSame(root, front.prepare(front, 3, 13, 0f))
                front.source = replacement
                assertTrue(root.scene.isClosed)
                assertTrue(effects.isClosed)
                val next = assertNotNull(front.prepare(front, 4, 14, 0f))
                assertNotNull(next.child("other"))
                assertNull(next.child("part"))
                val node = requireNotNull(front.sceneObject)
                node.setComponentEnabled(front.componentId, false)
                assertTrue(next.scene.isClosed)
                assertNull(front.prepare(front, 5, 15, 0f))
                node.setComponentEnabled(front.componentId, true)
                val restored = assertNotNull(front.prepare(front, 6, 16, 0f))
                front.source = null
                assertTrue(restored.scene.isClosed)
                assertNull(front.prepare(front, 7, 17, 0f))
                assertFalse(other.scene.isClosed)
                screen.remove()
                assertTrue(other.scene.isClosed)
            }
        } finally {
            ScenePrefabs.unregister(assets.namespace)
            registrations.asReversed().forEach { it.close() }
        }
    }

    @Test
    fun `a prefab cannot recursively render itself through another surface`() {
        val assets = TestPrefabSource("test_recursive_view")
        val source = SceneSource("test_recursive_view:terminal.prefab")
        ScenePrefabs.register(assets)
        try {
            Scene(SceneContext.SERVER_DATA).use { author ->
                val screen = author.create("display")
                screen.addComponent<UiSurface>()
                screen.create("nested").attach(UiSceneView(source))
                assets.files[requireNotNull(ScenePrefabs.parse(source.location))] = ScenePrefab.capture(screen)
            }
            Scene(ClientSceneContext()).use { scene ->
                val screen = scene.create("display")
                screen.addComponent<UiSurface>()
                val node = screen.create("outer")
                node.attach(UiSceneView(source))
                val outer = assertNotNull(node.componentOfType<ClientUiSceneView>())
                val root = assertNotNull(outer.prepare(outer, 1, 1, 0f))
                val nested = assertNotNull(root.child("nested")?.componentOfType<ClientUiSceneView>())
                assertNull(nested.prepare(nested, 1, 1, 0f))
            }
        } finally {
            ScenePrefabs.unregister(assets.namespace)
        }
    }

    @Test
    fun `the camera pose is local and faces negative Z after a prefab round trip`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val screen = scene.create("screen")
            screen.addComponent<UiSurface>()
            val view = screen.create("view")
            val asset = SceneSource("test:models/character.glb")
            view.attach(UiSceneView(asset, cameraPosition = Vec3f(2f, 0f, 0f), cameraRotation = Vec3f(0f, 90f, 0f)))
            val copy = scene.create("copy")
            ScenePrefab.capture(screen).applyTo(copy)
            val restored = assertNotNull(copy.child("view"))
            val camera = assertNotNull(restored.componentOfType<UiSceneView>())
            val center = camera.viewMatrix().transformPosition(Vector3f())
            assertEquals(0f, center.x, 0.0001f)
            assertEquals(-2f, center.z, 0.0001f)
            assertEquals(asset, camera.source)
            val packet = assertNotNull(SceneComponentData.encode(camera, true, syncOnly = true))
            camera.source = null
            assertTrue(SceneComponentData.set(restored, camera.componentId, packet, syncOnly = true))
            assertEquals(asset, camera.source)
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
