package ru.hollowhorizon.hollowengine.common.ui.scene

import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeVfxDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.bytes
import ru.hollowhorizon.hollowengine.client.ui.inspector.ComponentJson
import ru.hollowhorizon.hollowengine.client.ui.inspector.withField
import ru.hollowhorizon.hollowengine.client.ui.style.*
import ru.hollowhorizon.hollowengine.client.ui.text.Bold
import ru.hollowhorizon.hollowengine.client.ui.text.Wave
import ru.hollowhorizon.hollowengine.client.ui.text.UiTextEffect
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.animation.AnimationMoment
import ru.hollowhorizon.hollowengine.common.animation.AnimationScenePlayer
import ru.hollowhorizon.hollowengine.common.animation.CurveKey
import ru.hollowhorizon.hollowengine.common.animation.PropertyAnimationTrack
import ru.hollowhorizon.hollowengine.common.animation.TrackCurve
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.models.AnimatorComponent
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeBinding
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeScript
import ru.hollowhorizon.hollowengine.common.scripting.nodes.TestNodeProgram
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptId
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.Color
import java.io.ByteArrayOutputStream
import java.util.*
import kotlin.test.*
import ru.hollowhorizon.hollowengine.client.ui.UiAlign as Alignment

class UiHierarchyTest : UiSceneFixture() {
    private class Ordinary : Component()

    @RequiresExtension(SceneObject::class)
    class WidgetScript(path: String, binding: NodeBinding) : NodeScript(path, binding)

    @Test
    fun `a material follows the local clip cursor through seek and releases it on stop`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val carrier = scene.create("carrier")
            carrier.attach(UiSurface())
            val node = carrier.create("widget")
            node.attach(UiBox())
            val id = UUID.randomUUID()
            node.attach(UiFilter(material("test:a.material") { float("Speed", 0f) }), id)
            val clock = requireNotNull(node.componentSet.entry(id)?.clipClock)
            val track = PropertyAnimationTrack(componentId = id, property = "effect.arguments.Speed",
                curves = listOf(TrackCurve(channel = 0, keys = listOf(CurveKey(value = 2f)))))
            val clip = AnimationAsset(duration = 4f, properties = listOf(track))
            val player = AnimationScenePlayer()
            for (time in listOf(2f, 2f, 0.25f)) {
                player.apply(node, null, listOf(AnimationMoment(clip, time, 1f)))
                assertEquals(time, clock.seconds)
            }
            player.clear()
            assertNull(clock.seconds)
            assertEquals(0f, ComponentFields.read(node.component(id)!!, track.property)!!.single())
        }
    }

    @Test
    fun `unmarked components stay on carriers while scripts and animation can also use widget nodes`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val carrier = scene.create("carrier")
            carrier.attachLocal(Ordinary())
            carrier.attach(UiSurface())
            val node = carrier.create("widget")
            assertFailsWith<IllegalArgumentException> { node.attachLocal(Ordinary()) }
            node.attach(UiButton())
            node.attachLocal(AnimatorComponent())
            TestNodeProgram(ScriptId("test", "widget.node.kts"), WidgetScript::class, construct = ::WidgetScript).use {
                val id = node.attachLocal(ComponentConfig(it.publish()))
                assertIs<ComponentConfig>(node.component(id))
            }
            node.attach(UiTextStyle())
            assertFailsWith<IllegalArgumentException> { node.attachLocal(Ordinary()) }
            assertFailsWith<IllegalArgumentException> { node.attachLocal(UiSurface()) }
            assertTrue(ComponentHierarchy.diagnostics(carrier).isEmpty())
        }
    }

    @Test
    fun `modifiers inherit widget requirements and marker dependencies survive removal attempts`() {
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("root")
            root.attach(UiSurface())
            assertFailsWith<IllegalArgumentException> { root.attach(UiMarker()) }
            val projection = root.attach(ScreenProjection())
            val marker = root.addComponent<UiMarker>()
            assertFalse(root.detach(projection))
            root.setComponentEnabled(projection, false)
            assertFalse(marker.isActive)
            root.setComponentEnabled(projection, true)
            assertTrue(marker.isActive)
            val child = root.create("child")
            val image = child.attach(UiImage())
            assertFailsWith<IllegalArgumentException> { child.attach(UiTextStyle()) }
            child.attach(UiOpacity())
            assertFalse(child.detach(image))
        }
    }

    @Test
    fun `style registration produces real HollowUi patches without overriding absent fields`() {
        val size = UiSize()
        val width = UiLength.Percent(0.5f)
        SceneStyleModifiers.write(size, UiProps.Width, width)
        val patch = listOf(SceneStyleModifiers.apply(size)).flattenModifiers().toStylePatch()
        assertEquals(width, patch[UiProps.Width])
        assertNull(patch[UiProps.Height])
        assertEquals(setOf(UiStyleProperty.WIDTH), patch.explicitProperties)
        SceneStyleModifiers.write(size, UiProps.Width, null)
        assertTrue(listOf(SceneStyleModifiers.apply(size)).flattenModifiers().toStylePatch().isEmpty())
        assertFailsWith<IllegalArgumentException> { SceneStyleModifiers.write(size, UiProps.Opacity, 1f) }
    }

    @Test
    fun `inspector initializes an override from the same style property and edits sealed values`() {
        val size = UiSize()
        val serializer = requireNotNull(ComponentJson.serializerOf(size))
        val id = ComponentJson.idOf(size)
        val body = requireNotNull(ComponentJson.encode(size))
        val initial = requireNotNull(ComponentJson.modifierDefault(id, "width"))
        val edited = assertIs<UiSize>(ComponentJson.decode(serializer, body.withField("width", initial)))
        assertEquals(UiProps.Width.defaultFor(null), SceneStyleModifiers.read(edited, UiProps.Width))
        val length = serializer.descriptor.getElementDescriptor(0)
        val sum = ComponentJson.subclassDescriptors(length).single { it.serialName == "add" }
        val replacement = body.withField("width", ComponentJson.defaultOfSubclass(sum))
        val updated = assertIs<UiSize>(ComponentJson.decode(serializer, replacement))
        assertIs<UiLength.Addition>(SceneStyleModifiers.read(updated, UiProps.Width))
    }

    @Test
    fun `sync codec preserves HollowUi enum and sealed paint variants`() {
        val alignment = UiAlign()
        SceneStyleModifiers.write(alignment, UiProps.AlignHorizontal, Alignment.SPACE_EVENLY)
        val paint = UiPaint.LinearGradient(30f, listOf(UiGradientStop(0.25f, Color.WHITE)))
        val background = UiBackground()
        SceneStyleModifiers.write(background, UiProps.Background, paint)
        Scene(SceneContext.SERVER).use { scene ->
            val panel = scene.create("panel")
            panel.attach(UiSurface())
            val widget = panel.create("box")
            widget.attach(UiBox())
            for (modifier in listOf(alignment, background)) {
                val data = requireNotNull(SceneComponentData.encode(modifier, enabled = true, syncOnly = true))
                assertTrue(SceneComponentData.set(widget, UUID.randomUUID(), data, syncOnly = true))
            }
            val align = requireNotNull(widget.componentOfType<UiAlign>())
            assertEquals(Alignment.SPACE_EVENLY, SceneStyleModifiers.read(align, UiProps.AlignHorizontal))
            val restored = requireNotNull(widget.componentOfType<UiBackground>())
            assertEquals(paint, SceneStyleModifiers.read(restored, UiProps.Background))
        }
    }

    @Test
    fun `text effects and shadows keep their order and parameters through sync and style application`() {
        val effects = listOf<UiTextEffect>(Wave(amplitude = 4f), Bold(weight = 0.1f))
        val shadows = listOf(UiShadow(blur = 3f, color = Color.WHITE), UiShadow(spread = 1f, inset = true))
        val textStyle = UiTextEffects().apply { SceneStyleModifiers.write(this, UiProps.TextEffects, effects) }
        val shadow = UiBoxShadow().apply { SceneStyleModifiers.write(this, UiProps.Shadows, shadows) }
        Scene(SceneContext.SERVER).use { scene ->
            val panel = scene.create("panel").apply { attach(UiSurface()) }
            val text = panel.create("text").apply { attach(UiText("Title")) }
            for (modifier in listOf(textStyle, shadow)) {
                val data = requireNotNull(SceneComponentData.encode(modifier, enabled = true, syncOnly = true))
                assertTrue(SceneComponentData.set(text, UUID.randomUUID(), data, syncOnly = true))
            }
            val patch = text.componentsOfType<UiStyleModifier>().map { SceneStyleModifiers.apply(it) }
                .flattenModifiers().toStylePatch()
            assertEquals(effects, patch[UiProps.TextEffects])
            assertEquals(shadows, patch[UiProps.Shadows])
        }
    }

    @Test
    fun `timeline drives generated nested fields on a detached copy`() {
        val size = UiSize()
        SceneStyleModifiers.write(size, UiProps.Width, UiLength.Px(4f))
        val track = PropertyAnimationTrack(
            property = "width.value",
            curves = listOf(TrackCurve(keys = listOf(CurveKey(value = 12f)))),
        )
        val preview = assertIs<UiSize>(ComponentFields.drive(size, track.property, 0f, track, 1f))
        assertEquals(UiLength.Px(12f), SceneStyleModifiers.read(preview, UiProps.Width))
        assertEquals(UiLength.Px(4f), SceneStyleModifiers.read(size, UiProps.Width))
    }

    @Test
    fun `widget scope follows the branch and invalid edits preserve the original tree`() {
        Scene(SceneContext.SERVER).use { scene ->
            val world = scene.create("world")
            val panel = world.create("panel")
            val surface = panel.attach(UiSurface())
            val group = panel.create("group")
            val box = group.attach(UiBox())
            val label = group.create("label")
            val textType = requireNotNull(ComponentRegistry.ofOrNull(UiText::class))
            assertTrue(label.canOfferInEditor(textType))
            assertFalse(world.canOfferInEditor(textType))
            assertFalse(world.accepts(UiText()))
            assertFailsWith<IllegalArgumentException> { world.attach(UiText()) }
            assertFailsWith<IllegalArgumentException> { label.attach(UiOpacity()) }
            val text = label.attach(UiText("Title"))
            SceneStyleModifiers.write(label.addComponent<UiTextStyle>(), UiProps.FontSize, UiFontSize.of(12f))
            assertFalse(label.canOfferInEditor(requireNotNull(ComponentRegistry.ofOrNull(UiImage::class))))
            assertFailsWith<IllegalArgumentException> { label.attachLocal(UiImage()) }
            assertFailsWith<IllegalArgumentException> { label.attachLocal(ChildOf()) }
            assertFailsWith<IllegalArgumentException> { label.create("invalid") }
            assertFailsWith<IllegalArgumentException> { label.attach(UiScroll()) }
            assertFailsWith<IllegalArgumentException> { group.reparent(world) }
            assertSame(panel, group.parent)
            assertFalse(panel.detach(surface))
            assertFalse(group.detach(box))
            assertFalse(label.detach(text))
            assertTrue(ComponentHierarchy.diagnostics(world).isEmpty())
            val other = world.create("other")
            other.attach(UiSurface())
            group.reparent(other)
            assertTrue(panel.detach(surface))
        }
    }

    @Test
    fun `a missing explicit source never substitutes the local surface`() {
        Scene(SceneContext.SERVER).use { scene ->
            val display = scene.create("display")
            val local = display.addComponent<UiSurface>()
            val remoteNode = scene.create("source")
            val remote = remoteNode.addComponent<UiSurface>()
            val projection = display.addComponent<ScreenProjection>()
            assertSame(local, projection.resolveSurface())
            projection.source = remote
            assertSame(remote, projection.resolveSurface())
            remoteNode.remove()
            assertNull(projection.resolveSurface())
            val replacement = scene.create("source").addComponent<UiSurface>()
            assertSame(replacement, projection.resolveSurface())
            projection.source = null
            assertSame(local, projection.resolveSurface())
        }
    }

    @Test
    fun `disabling a container suspends widget bindings without releasing the structure`() {
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("screen")
            root.attach(UiSurface())
            val list = root.create("list")
            val column = list.addComponent<UiColumn>()
            val scroll = list.addComponent<UiScroll>()
            val text = list.create("title").addComponent<UiText>()
            list.setComponentEnabled(column.componentId, false)
            assertFalse(scroll.isActive)
            assertFalse(text.isActive)
            assertFalse(list.detach(column.componentId))
            val label = requireNotNull(text.sceneObject)
            label.reparent(root)
            assertTrue(text.isActive)
            label.reparent(list)
            assertFalse(text.isActive)
            list.setComponentEnabled(column.componentId, true)
            assertTrue(scroll.isActive)
            assertTrue(text.isActive)
        }
    }

    @Test
    fun `prefab restores bindings and expressions regardless of component write order`() {
        val width = UiLength.Substraction(UiLength.Percent(1f), UiLength.Px(4f))
        val filter = UUID.randomUUID()
        val values = mapOf("Tint" to listOf(0.5f, 0.1f, 0.2f))
        val bytes = Scene(SceneContext.SERVER_DATA).use { scene ->
            val panel = scene.create("Panel")
            panel.attach(UiSurface(SurfaceResolution(800, 600)))
            val title = panel.create("Title")
            title.attach(UiText("Title"))
            val icon = panel.create("Icon")
            icon.attach(UiImage("example:icon"))
            SceneStyleModifiers.write(icon.addComponent<UiSize>(), UiProps.Width, width)
            icon.attach(UiAnchor())
            icon.componentOfType<UiAnchor>()!!.target = title
            icon.attach(UiFilter(UiFilterEffect.Shader("example:one", vectors = values)), filter)
            icon.attach(UiFilter(UiFilterEffect.Shader("example:two"), order = 1))
            panel.addComponent<ScreenProjection>().source = panel.componentOfType<UiSurface>()
            val prefab = ScenePrefab.capture(panel)
            val (writes, nodes) = prefab.ops.partition { it is PrefabOp.SetComponent }
            ByteArrayOutputStream().also { prefab.withOps(nodes + writes.reversed()).write(it) }.toByteArray()
        }
        for (context in listOf(SceneContext.CLIENT_DATA, SceneContext.SERVER)) {
            Scene(context).use { scene ->
                val root = scene.create("Restored")
                ScenePrefab.read(bytes.inputStream()).applyTo(root)
                assertTrue(ComponentHierarchy.diagnostics(root).isEmpty())
                val icon = requireNotNull(root.child("Icon"))
                assertEquals(
                    width,
                    SceneStyleModifiers.read(requireNotNull(icon.componentOfType<UiSize>()), UiProps.Width)
                )
                assertSame(root.child("Title"), icon.componentOfType<UiAnchor>()?.target)
                assertEquals(
                    values,
                    assertIs<UiFilterEffect.Shader>((icon.component(filter) as UiFilter).effect).vectors
                )
                assertEquals(2, icon.componentsOfType<UiFilter>().size)
                assertEquals(SurfaceResolution(800, 600), root.componentOfType<UiSurface>()?.resolution)
                assertSame(root.componentOfType<UiSurface>(), root.componentOfType<ScreenProjection>()?.source)
            }
        }
    }

    @Test
    fun `missing UI scope survives loading and recovers when its host is restored`() {
        val textId = UUID.randomUUID()
        val data = requireNotNull(SceneComponentData.encode(UiText("Saved"), true))
        val prefab = ScenePrefab.of(
            ops = listOf(
                PrefabOp.AddNode(name = "Label"),
                PrefabOp.SetComponent(listOf("Label"), textId, data),
            )
        )
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("Panel")
            assertFailsWith<IllegalArgumentException> { prefab.applyTo(root) }
            assertNull(root.child("Label"))
            PrefabOverrides.replace(root, prefab)
            val label = requireNotNull(root.child("Label"))
            val text = assertIs<UiText>(label.component(textId))
            assertFalse(text.isActive)
            assertTrue(label.componentEnabled(textId))
            assertTrue(ComponentHierarchy.diagnostics(root).single().message.contains("Panel/Label"))
            assertTrue(ScenePrefab.capture(root).ops.filterIsInstance<PrefabOp.SetComponent>().any { it.id == textId })
            val surface = root.attach(UiSurface())
            assertTrue(text.isActive)
            root.setComponentEnabled(surface, false)
            assertFalse(text.isActive)
            root.setComponentEnabled(surface, true)
            assertTrue(text.isActive)
            assertSame(text, label.component(textId))
        }
    }

    @Test
    fun `network edits cannot attach a widget to a world node or remove a required container`() {
        Scene(SceneContext.SERVER).use { scene ->
            val world = scene.create("World")
            val raw = requireNotNull(SceneComponentData.encode(UiBox(), true, syncOnly = true))
            val edit = SceneEdit.Component(world.address, UUID.randomUUID(), null, raw)
            assertFalse(edit.applyTo(world, syncOnly = true))
            assertTrue(world.components.isEmpty())
            world.attach(UiSurface())
            val box = world.create("box")
            val add = edit.copy(target = box.address)
            assertTrue(add.applyTo(world, syncOnly = true))
            box.create("label").attach(UiText())
            assertFalse(add.inverse().applyTo(world, syncOnly = true))
            assertTrue(box.hasEnabledComponent<UiBox>())
        }
    }

    @Test
    fun `copying a UI branch binds internal anchors to the copy and preserves outside targets`() {
        val bytes = Scene(SceneContext.SERVER_DATA).use { scene ->
            val panel = scene.create("panel")
            panel.attach(UiSurface())
            val other = panel.create("other")
            other.attach(UiText())
            val box = panel.create("box")
            box.attach(UiBox())
            val title = box.create("title")
            title.attach(UiText())
            val icon = box.create("icon")
            icon.attach(UiImage())
            icon.addComponent<UiAnchor>().target = title
            icon.addComponent<UiAction>().target = other
            val prefab = ScenePrefab.capture(panel)
            val (writes, nodes) = prefab.ops.partition { it is PrefabOp.SetComponent }
            prefab.withOps(nodes + writes.reversed()).bytes()
        }
        HollowIdePrefabDocument(bytes).use { doc ->
            val box = requireNotNull(doc.root.child("box"))
            val copy = requireNotNull(HollowIdeVfxDocument(doc).duplicateNode(box.address))
            HollowIdePrefabDocument(doc.encode()).use { reopened ->
                assertTrue(reopened.diagnostics.isEmpty(), reopened.diagnostics.toString())
                val duplicate = requireNotNull(reopened.root.scene.resolve(copy))
                val icon = requireNotNull(duplicate.child("icon"))
                assertSame(duplicate.child("title"), icon.config<UiAnchor>()?.refAddress("target")?.let(icon::resolveAddress))
                assertSame(reopened.root.child("other"), icon.config<UiAction>()?.refAddress("target")?.let(icon::resolveAddress))
            }
        }
    }

    @Test
    fun `standalone content is editable but may only be inserted into a UI host`() {
        val host = object : SceneContext, UiContentHost {
            override val side = LogicalSide.CLIENT
            override val runsLifecycles = false
        }
        val content = Scene(host).use { scene ->
            val root = scene.create("Content")
            root.attach(UiColumn())
            root.create("Title").attach(UiText("Title"))
            ScenePrefab.capture(root)
        }
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("Root")
            assertFailsWith<IllegalArgumentException> { ScenePrefab.insert(root, "bad", content, false) }
            assertNull(root.child("bad"))
            root.attach(UiSurface())
            ScenePrefab.insert(root, "good", content, false)
            assertEquals("Title", root.child("good")?.child("Title")?.componentOfType<UiText>()?.text)
        }
    }
}
