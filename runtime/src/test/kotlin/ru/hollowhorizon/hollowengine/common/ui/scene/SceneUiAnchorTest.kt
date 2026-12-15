package ru.hollowhorizon.hollowengine.common.ui.scene

import net.minecraft.locale.Language
import net.minecraft.network.chat.FormattedText
import net.minecraft.server.packs.resources.ResourceManager
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiAnchorIssue
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.layout.shownRect
import ru.hollowhorizon.hollowengine.client.ui.scene.SceneUiHost
import ru.hollowhorizon.hollowengine.client.ui.style.UiProps
import ru.hollowhorizon.hollowengine.client.ui.text.UiFontResources
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.scene.*
import kotlin.test.*

class SceneUiAnchorTest : UiSceneFixture() {
    @Test
    fun `a language reload moves an anchor without an edit to the source scene`() {
        val previous = Language.getInstance()
        val key = "test.anchor.title"
        fun translate(message: String) {
            Language.inject(object : Language() {
                override fun getOrDefault(key: String, fallback: String) = if (key == "test.anchor.title") message
                    else previous.getOrDefault(key, fallback)
                override fun has(key: String) = key == "test.anchor.title" || previous.has(key)
                override fun isDefaultRightToLeft() = false
                override fun getVisualOrder(text: FormattedText) = previous.getVisualOrder(text)
            })
            UiFontResources.onResourceManagerReload(ResourceManager.Empty.INSTANCE)
        }
        try {
            translate("A")
            Scene(SceneContext.CLIENT_DATA).use { scene ->
                val root = scene.create("display")
                val source = root.addComponent<UiSurface>()
                val title = root.create("title")
                title.attach(UiText(key, translate = true))
                val follower = root.control("button")
                follower.addComponent<UiAnchor> {
                    targetPoint = AnchorPoint(1f, 0f)
                    selfPoint = AnchorPoint(0f, 0f)
                }.target = title
                SceneUiHost().use { host ->
                    val mount = host.show("test", source)
                    val before = assertNotNull(mount.layoutOf(host.draw(), follower)).shownRect()
                    translate("A much wider title")
                    val frame = host.draw()
                    val after = assertNotNull(mount.layoutOf(frame, follower)).shownRect()
                    assertTrue(after.x > before.x)
                    assertEquals(assertNotNull(mount.layoutOf(frame, title)).rect.width, after.x)
                }
            }
        } finally {
            Language.inject(previous)
            UiFontResources.onResourceManagerReload(ResourceManager.Empty.INSTANCE)
        }
    }

    @Test
    fun `a target pose and availability update placement and input in the same frame`() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("display")
            val surface = root.addComponent<UiSurface>()
            val button = root.control("button")
            button.localTransform.translate(8f, 0f, 0f)
            val anchor = button.addComponent<UiAnchor> {
                targetPoint = AnchorPoint(1f, 0.5f)
                selfPoint = AnchorPoint(0f, 0.5f)
            }
            val label = root.create("label")
            val text = label.addComponent<UiText> { this.text = "A" }
            label.localTransform.translate(40f, 64f, 0f)
            anchor.target = label
            SceneUiHost().use { host ->
                val mount = host.show("test", surface, interactive = true)
                fun HollowUiFrame.item(node: SceneObject) =
                    assertNotNull(mount.layoutOf(this, node))
                fun checkPlacement(): UiRect {
                    val frame = host.draw()
                    val target = frame.item(label).shownRect()
                    val rect = frame.item(button).shownRect()
                    assertEquals(target.x + target.width + 8f, rect.x, 0.001f)
                    assertEquals(target.y + target.height / 2f, rect.y + rect.height / 2f, 0.001f)
                    assertEquals(mount.nodeId(button), frame.hitTest(rect.x + 5f, rect.y + 5f)?.node?.id)
                    assertNull(frame.hitTest(10f, 5f))
                    return rect
                }
                val initial = checkPlacement()
                text.text = "Longer text"
                val wider = checkPlacement()
                assertTrue(wider.x > initial.x)
                label.localTransform.translate(21f, 0f, 0f)
                assertEquals(wider.x + 21f, checkPlacement().x, 0.001f)
                label.isVisible = false
                val fallback = host.draw()
                assertEquals(UiAnchorIssue.MISSING_TARGET, fallback.item(button).anchor?.issue)
                assertEquals(8f, fallback.item(button).shownRect().x)
                assertSame(label, anchor.target)
                label.isVisible = true
                checkPlacement()
                button.setComponentEnabled(anchor.componentId, false)
                assertNull(host.draw().item(button).anchor)
                assertEquals(8f, button.localTransform.translation.x)
            }
        }
    }

    @Test
    fun `anchors use parent padding and the logical surface of each presentation`() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("display")
            val source = root.addComponent<UiSurface> { resolution = SurfaceResolution(160, 90) }
            val box = root.create("box")
            box.attach(UiBox())
            box.localTransform.translate(10f, 5f, 0f)
            val size = box.addComponent<UiSize>()
            SceneStyleModifiers.write(size, UiProps.Width, 130.px)
            SceneStyleModifiers.write(size, UiProps.Height, 75.px)
            SceneStyleModifiers.write(box.addComponent<UiPadding>(), UiProps.Padding, UiInsets.all(5.px))
            val item = box.control("item")
            val anchor = item.addComponent<UiAnchor> {
                targetPoint = AnchorPoint(1f, 1f)
                selfPoint = AnchorPoint(1f, 1f)
            }
            SceneUiHost().use { host ->
                val mounts = listOf(host.show("first", source), host.show("second", source))
                fun positions() = host.draw().let { frame ->
                    mounts.map { mount ->
                        assertNotNull(mount.layoutOf(frame, item)).shownRect()
                    }
                }
                assertEquals(List(2) { UiRect(70f, 86f, 200f, 64f) }, positions())
                anchor.target = root
                assertEquals(List(2) { UiRect(120f, 116f, 200f, 64f) }, positions())
                anchor.target = null
                assertEquals(List(2) { UiRect(70f, 86f, 200f, 64f) }, positions())
                val other = scene.create("other")
                other.addComponent<UiSurface>()
                assertFailsWith<IllegalArgumentException> { anchor.target = other }
                assertNull(anchor.target)
            }
        }
    }

    @Test
    fun `seeking an anchor field recomputes placement without changing the authored pose`() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("display")
            val source = root.addComponent<UiSurface>()
            val item = root.control("button")
            val anchor = item.addComponent<UiAnchor> { selfPoint = AnchorPoint(0f, 0f) }
            item.localTransform.translate(7f, 0f, 0f)
            val curve = TrackCurve(keys = listOf(
                CurveKey(0f, 0f, CurveInterpolation.LINEAR),
                CurveKey(1f, 1f, CurveInterpolation.LINEAR),
            ))
            val asset = AnimationAsset(properties = listOf(
                PropertyAnimationTrack(SceneAddress.self("button"), anchor.componentId, "targetPoint.x", listOf(curve))
            ))
            val playback = AnimationScenePlayer()
            SceneUiHost().use { host ->
                val mount = host.show("test", source)
                fun position() = assertNotNull(mount.layoutOf(host.draw(), item)).shownRect().x
                fun seek(t: Float): Float {
                    playback.apply(root, null, listOf(AnimationMoment(asset, time = t, weight = 1f)))
                    return position()
                }
                assertEquals(247f, seek(0.75f), 0.001f)
                assertEquals(87f, seek(0.25f), 0.001f)
                assertEquals(247f, seek(0.75f), 0.001f)
                playback.clear()
                assertEquals(167f, position(), 0.001f)
                assertEquals(7f, item.localTransform.translation.x)
            }
        }
    }
}
