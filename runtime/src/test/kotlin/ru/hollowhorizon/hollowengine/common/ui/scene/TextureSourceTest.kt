package ru.hollowhorizon.hollowengine.common.ui.scene

import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.common.textures.TextureProvider
import ru.hollowhorizon.hollowengine.common.textures.textureSource
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.ui.material
import ru.hollowhorizon.hollowengine.client.ui.panels.SceneImageSource
import ru.hollowhorizon.hollowengine.client.ui.scene.SceneUiHost
import ru.hollowhorizon.hollowengine.client.ui.style.*
import ru.hollowhorizon.hollowengine.common.scene.*
import kotlin.test.*

class TextureSourceTest : UiSceneFixture() {
    @Test
    fun `a frame built off thread defers texture requests and rejects stale attachments`() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val canvas = scene.create("A")
            val display = canvas.addComponent<UiSurface>()
            val provider = scene.create("B").addComponent<UiSurface> { resolution = SurfaceResolution(128, 64) }
            val icon = canvas.create("icon")
            icon.addComponent<UiImage> { this.provider = icon.textureSource(provider) }
            var draws = 0
            SceneUiHost(images = { SceneImageSource { draws++; ResourceLocation.parse("test:deferred") } },
                onEvent = {}, deferImages = true).use { host ->
                host.show("test", display)
                val frame = host.frame(200f, 100f, -1f, -1f, 0)
                assertEquals(0, draws)
                val read = frame.copy(materialTime = 0.5f).textureRequests.values.single()
                assertEquals("test:deferred", read().toString())
                assertEquals(1, draws)
                provider.sceneObject!!.remove()
                assertNull(read())
                assertEquals(1, draws)
            }
        }
    }

    @Test
    fun `a copied prefab resolves texture outputs in its own branch and shares the image between consumers`() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val original = scene.create("original")
            val display = original.create("display")
            display.addComponent<UiSurface>()
            val provider = original.create("monitor").addComponent<UiSurface> { resolution = SurfaceResolution(96, 48) }
            val icon = display.create("icon")
            val link = icon.textureSource(provider)
            icon.addComponent<UiImage> { this.provider = link }
            val shader = material("test:shader.post") { texture("Input", link) }
            val background = icon.addComponent<UiBackground>()
            SceneStyleModifiers.write(background, UiProps.Background, UiPaint.Shader(shader))
            icon.addComponent<UiFilter> {
                effect = shader
                mask = UiFilterMask(UiFilterMask.Input.Image(link, MaskChannel.RED), inverted = true)
            }
            val copy = scene.create("copy")
            ScenePrefab.capture(original).applyTo(copy)
            val node = copy.child("display")!!.child("icon")!!
            val restored = copy.child("monitor")!!.componentOfType<UiSurface>()!!
            val ref = node.componentOfType<UiImage>()!!.provider!!
            assertSame(restored, ref.resolve(node))
            assertNotSame(provider, ref.resolve(node))
            val screen = copy.child("display")!!.componentOfType<UiSurface>()!!
            var calls = 0
            SceneUiHost(images = {
                assertSame(restored, it)
                SceneImageSource { request ->
                    calls++
                    ResourceLocation.parse("test:live/${request.size.width}")
                }
            }, onEvent = {}).use { host ->
                val view = host.show("test", screen)
                val frame = host.frame(200f, 100f, -1f, -1f, 0)
                val style = assertNotNull(frame.nodeByIdentifier(requireNotNull(view.nodeId(node)))).resolvedSnapshot
                assertEquals("test:live/96", style[UiProps.Image])
                val chain = style[UiProps.Filter]
                val mask = assertNotNull(chain.masks.single())
                assertEquals(UiFilterMask.Input.Image(TextureSource.Asset("test:live/96"), MaskChannel.RED), mask.input)
                assertTrue(mask.inverted)
                val material = assertIs<UiFilterEffect.Shader>(chain.effects.single())
                assertEquals("test:live/96", material.textures["Input"])
                assertEquals(material.textures, assertIs<UiPaint.Shader>(style[UiProps.Background]).material.textures)
                assertEquals(1, calls)
            }
        }
    }

    @Test
    fun `named component addresses distinguish multiple attachments and never retarget after removal`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val canvas = scene.create("canvas")
            canvas.addComponent<UiSurface>()
            val widget = canvas.create("box")
            widget.addComponent<UiBox>()
            val first = widget.addComponent<UiFilter>()
            val second = widget.addComponent<UiFilter>()
            val ref = canvas.componentAddressOf(second)
            assertSame(second, ref.resolve<UiWidgetModifier>(canvas))
            assertNull(ref.resolve<TextureProvider>(canvas))
            assertTrue(widget.detach(second.componentId))
            assertNull(ref.resolve<UiFilter>(canvas))
            assertSame(first, widget.componentOfType<UiFilter>())
        }
    }

    @Test
    fun `image mask and material inputs reject cycles and wrong component types`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val a = scene.create("A")
            val b = scene.create("B")
            val first = a.addComponent<UiSurface>()
            val second = b.addComponent<UiSurface>()
            val one = a.create("one")
            val image = one.addComponent<UiImage>()
            val two = b.create("two")
            two.addComponent<UiBox>()
            val filter = two.addComponent<UiFilter>()
            assertFailsWith<IllegalArgumentException> { one.textureSource(second, "depth") }
            assertFailsWith<IllegalArgumentException> {
                image.provider = TextureSource.Output(one.componentAddressOf(filter), "color")
            }
            assertNull(image.provider)
            image.provider = one.textureSource(second)
            val link = two.textureSource(first)
            assertFailsWith<IllegalArgumentException> { filter.mask = UiFilterMask(UiFilterMask.Input.Image(link)) }
            assertNull(filter.mask)
            assertFailsWith<IllegalArgumentException> {
                filter.effect = material("test:shader.post") { texture("Mask", link) }
            }
            val background = two.addComponent<UiBackground>()
            assertFailsWith<IllegalArgumentException> {
                SceneStyleModifiers.write(background, UiProps.Background, UiPaint.Image("", link))
            }
        }
    }
}
