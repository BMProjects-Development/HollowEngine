package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.common.textures.textureSource
import org.junit.jupiter.api.io.TempDir
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.selectAllKeys
import ru.hollowhorizon.hollowengine.client.ui.style.*
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.models.LayerBlendMode
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.common.utils.Color
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*

class DiscreteAnimationTest : SceneEditorFixture() {
    private fun step(value: Any) = assertNotNull(AnimationValueTypes.discrete(value))

    @Test
    fun `switching companion animations pastes text into the same component of the new file`(@TempDir dir: Path) = editor {
        preview.sync(vfxDocument, "")
        val label = root.child("label")!!
        val id = label.configEntry<UiButton>()!!.key
        val track = PropertyAnimationTrack(
            SceneAddress.self("label"), id, "label", discrete = listOf(DiscreteKey(0.5f, step("Hello"))),
        )
        fun option(name: String, asset: AnimationAsset): SceneAnimOption {
            val path = dir.resolve("$name.anim")
            Files.write(path, AnimationFormat.write(asset))
            return SceneAnimOption(name, path.toString(), "test:$name.anim", true)
        }
        val source = option("first", AnimationAsset(properties = listOf(track)))
        val dest = option("second", AnimationAsset())
        animations.select(source)
        animations.session!!.timeline.run {
            selectAllKeys()
            assertEquals(1, selectedKeyframes.size)
            copySelectedKeyframes()
        }
        animations.select(dest)
        animations.session!!.timeline.pasteKeyframes(0.75f)
        animations.select(source)
        assertEquals(0.5f, animations.document!!.animation.properties.single().discrete.single().time)
        animations.select(dest)
        val saved = animations.document!!.animation.properties.single()
        assertEquals(id, saved.componentId)
        assertEquals(listOf(DiscreteKey(0.75f, step("Hello"))), saved.discrete)
    }

    @Test
    fun `record replace undo and reopen discrete keys without changing rest`(@TempDir dir: Path) = editor {
        preview.sync(vfxDocument, "")
        ui.switch(SurfaceMode.UI)
        val path = dir.resolve("label.anim")
        Files.write(path, AnimationFormat.write(AnimationAsset(duration = 2f)))
        val option = SceneAnimOption("label", path.toString(), "test:label.anim", true)
        animations.select(option)
        val session = assertNotNull(animations.session)
        val timeline = session.timeline
        timeline.isRecording = true
        val node = root.child("label")!!
        val button = node.config<UiButton>()!!
        val buttonId = node.configEntry<UiButton>()!!.key
        selectComponent(node.address, buttonId)
        fun record(time: Float, value: String) {
            timeline.applyCurrentTime(time)
            animations.stepPreview(0f)
            ui.edits.change(node, buttonId, button.with(UiButton::label, value))
        }
        fun keys() = animations.document!!.animation.properties.single().discrete
        record(0.5f, "dialog.first")
        assertEquals(step("dialog.first"), keys().single().value)
        record(0.5f, "Привет")
        assertEquals(listOf(DiscreteKey(0.5f, step("Привет"))), keys())
        assertTrue(timeline.history.undo())
        assertEquals(step("dialog.first"), keys().single().value)
        assertTrue(timeline.history.redo())
        record(1f, "")
        val property = timeline.groups.flatMap { it.allProperties() }.single { it.keyframes.isNotEmpty() }
        timeline.select(listOf(property.keyframes.first()), additive = false)
        timeline.copySelectedKeyframes()
        timeline.pasteKeyframes(1.5f)
        assertEquals(listOf(step("Привет"), step(""), step("Привет")), keys().map { it.value })
        animations.saveIfModified()
        animations.select(option)
        fun seek(time: Float): String {
            animations.session!!.timeline.applyCurrentTime(time)
            animations.stepPreview(0f)
            return preview.node(node.address)!!.componentOfType<UiButton>()!!.label
        }
        assertEquals("", seek(1f))
        assertEquals("Привет", seek(0.5f))
        assertEquals("label", seek(0.49f))
        assertEquals("Привет", seek(1.5f))
        assertEquals("label", button[UiButton::label])
    }

    @Test
    fun `editing a neighboring field leaves unavailable addon tracks intact`(@TempDir dir: Path) = editor {
        preview.sync(vfxDocument, "")
        val label = root.child("label")!!
        val button = label.config<UiButton>()!!
        val buttonId = label.configEntry<UiButton>()!!.key
        val opaque = step("unavailable").copy(typeId = "test:unavailable")
        val missing = PropertyAnimationTrack(
            SceneAddress.self("label"), buttonId, "label", discrete = listOf(DiscreteKey(0f, opaque)),
        )
        val path = dir.resolve("unavailable.anim")
        Files.write(path, AnimationFormat.write(AnimationAsset(properties = listOf(missing))))
        animations.select(SceneAnimOption("unavailable", path.toString(), "test:unavailable.anim", true))
        val timeline = animations.session!!.timeline
        timeline.isRecording = true
        timeline.applyCurrentTime(0.5f)
        animations.stepPreview(0f)
        assertEquals("label", preview.node(label.address)!!.componentOfType<UiButton>()!!.label)
        ui.edits.change(label, buttonId, button.with(UiButton::translate, true))
        animations.saveIfModified()
        val tracks = AnimationFormat.read(Files.readAllBytes(path)).properties
        assertEquals(missing, tracks.single { it.property == "label" })
        assertEquals("hollowengine:boolean", tracks.single { it.property == "translate" }.valueType)
    }

    @Test
    fun `recording a sampler change writes one key even when switching storage slots`(@TempDir dir: Path) = editor {
        val label = root.child("label")!!
        val id = label.configEntry<UiFilter>()!!.key
        val shader = UiFilterEffect.Shader("test:shader", textures = mapOf("Input" to "test:base.png"))
        ui.edits.change(label, id, (label.component(id) as ComponentConfig).with(UiFilter::effect, shader))
        preview.sync(vfxDocument, "")
        val path = dir.resolve("sampler.anim")
        Files.write(path, AnimationFormat.write(AnimationAsset(duration = 2f)))
        animations.select(SceneAnimOption("sampler", path.toString(), "test:sampler.anim", true))
        val timeline = animations.session!!.timeline
        timeline.isRecording = true
        val filter = label.component(id) as ComponentConfig
        val provider = root.scene.create("other").addComponent<UiSurface>()
        val link = label.textureSource(provider)
        fun record(time: Float, source: TextureSource) {
            timeline.applyCurrentTime(time)
            ui.edits.change(label, id, filter.with(UiFilter::effect, shader.withSource("Input", source)))
        }
        record(0.25f, link)
        record(0.75f, TextureSource.Asset("test:after.png"))
        val track = animations.document!!.animation.properties.single()
        assertEquals("effect.textures.Input", track.property)
        assertEquals(listOf(step(link), step(TextureSource.Asset("test:after.png"))), track.discrete.map { it.value })
        assertEquals(shader, filter[UiFilter::effect])
        val key = timeline.allProperties().single { it.keyframes.isNotEmpty() }.keyframes.last()
        timeline.select(listOf(key), additive = false)
        val updated = step(TextureSource.Asset("test:edited.png"))
        timeline.setSelectedKeyframeValue(key, updated)
        assertEquals(updated, animations.document!!.animation.properties.single().discrete.last().value)
        assertTrue(timeline.history.undo())
        assertEquals(track, animations.document!!.animation.properties.single())
    }

    @Test
    fun `a looping nested clip resolves the screen inside its own scope and releases it on rewind`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val stage = scene.create("stage")
            stage.create("monitor").addComponent<UiSurface>()
            val actor = stage.create("actor")
            val monitor = actor.create("monitor").addComponent<UiSurface>()
            val canvas = actor.create("canvas")
            canvas.addComponent<UiSurface>()
            val leaf = canvas.create("icon")
            val image = leaf.addComponent<UiImage> { texture = "test:rest.png" }
            val source = leaf.textureSource(monitor)
            val local = source.copy(target = source.target.copy(node = SceneAddress.self("monitor")))
            val track = PropertyAnimationTrack(SceneAddress.self("canvas", "icon"), image.componentId, "texture",
                discrete = listOf(DiscreteKey(0.25f, step(local))))
            val nested = AnimationClipPlacement(clip = "test:nested_icon", length = 3f, target = SceneAddress.self("actor"))
            AnimationAssets.put(nested.clip, AnimationAsset(duration = 1f, properties = listOf(track)))
            val parent = AnimationAsset(duration = 3f, clips = listOf(nested))
            val player = AnimationScenePlayer()
            fun seek(time: Float) {
                val moments = mutableListOf<AnimationMoment>()
                AnimationNla.collectMoments(parent, time, 1f, null, false, moments)
                player.apply(stage, null, moments)
            }
            seek(0.25f)
            assertSame(monitor, image.provider?.resolve(leaf))
            seek(0.25f)
            assertSame(monitor, image.provider?.resolve(leaf))
            seek(1.05f)
            assertNull(image.provider)
            assertEquals("test:rest.png", image.texture)
            seek(2.75f)
            assertSame(monitor, image.provider?.resolve(leaf))
            monitor.sceneObject!!.remove()
            seek(2.8f)
            assertNull(image.provider?.resolve(leaf))
            assertEquals(listOf("actor", "monitor"), image.provider?.target?.node?.path)
            player.clear()
        }
    }

    @Test
    fun `asset fields retain their type and do not require the file to be loaded`() {
        val base = TextureSource.Asset("test:base.png")
        val missing = TextureSource.Asset("test:missing.png")
        val decal = Decal(material = MaterialRef.Inline(MaterialSpec(textures = mapOf(MaterialSpec.ALBEDO to base))))
        val property = "material.material.textures.${MaterialSpec.ALBEDO}"
        val field = ComponentFields.animatable(decal).single { it.name == property }
        assertEquals(step(base), field.discrete)
        assertEquals(field.discrete, ComponentFields.readDiscrete(decal, property))
        val track = PropertyAnimationTrack(property = property, discrete = listOf(DiscreteKey(1f, step(missing))))
        val data = AnimationFormat.write(AnimationAsset(properties = listOf(track)))
        val loaded = AnimationFormat.read(data).properties.single()
        fun drive(value: PropertyAnimationTrack) =
            (ComponentFields.drive(decal, property, 1f, value, 1f) as Decal).textureInputs().single()
        assertEquals(missing, drive(loaded))
        assertEquals(base, drive(loaded.copy(discreteVisible = false)))
        assertEquals(base, decal.textureInputs().single())
    }

    @Test
    fun `nla chooses per field at the crossfade and respects upper layers and release`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val root = scene.create("actor")
            root.addComponent<UiSurface>()
            val label = root.create("line").addComponent<UiText> { text = "rest" }
            fun clip(value: String, start: Float = 0f) = AnimationAsset(duration = 2f, properties = listOf(
                PropertyAnimationTrack(SceneAddress.self("line"), label.componentId, "text",
                    discrete = listOf(DiscreteKey(start, step(value)))),
            ))
            val a = AnimationClipPlacement(clip = "test:step_a", length = 2f)
            val b = AnimationClipPlacement(clip = "test:step_b", start = 1f, length = 2f)
            AnimationAssets.put(a.clip, clip("a"))
            AnimationAssets.put(b.clip, clip("b"))
            val player = AnimationScenePlayer()
            fun seek(time: Float, clips: List<AnimationClipPlacement> = listOf(b, a), upper: AnimationMoment? = null): String {
                val moments = mutableListOf<AnimationMoment>()
                AnimationNla.collectMoments(AnimationAsset(clips = clips), time, 1f, null, false, moments)
                if (upper != null) moments += upper
                player.apply(root, null, moments)
                return label.text
            }
            assertEquals("a", seek(1.1f))
            assertEquals("b", seek(1.5f))
            assertEquals("b", seek(1.9f))
            assertEquals("a", seek(1.1f))
            assertEquals("b", seek(1.1f, listOf(a, b.copy(row = 1))))
            assertEquals("a", seek(1.9f, listOf(a, b.copy(blendMode = LayerBlendMode.Additive))))
            assertEquals("a", seek(1.1f, upper = AnimationMoment(clip("later", 1f), 0.9f, 1f)))
            assertEquals("upper", seek(1.1f, upper = AnimationMoment(clip("upper"), 0f, 0.01f)))
            assertEquals("rest", seek(0f, emptyList(), AnimationMoment(clip("zero"), 0f, 0f)))
            assertEquals("b", seek(1.5f))
            player.clear()
            assertEquals("rest", label.text)
        }
    }

    @Test
    fun `image sampler mask and enum survive NBT relocation and restore as complete bindings`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val root = scene.create("root")
            val display = root.create("screen")
            val surface = display.addComponent<UiSurface>()
            val provider = root.create("monitor").addComponent<UiSurface>()
            val icon = display.create("icon")
            val output = icon.textureSource(provider)
            val image = icon.addComponent<UiImage> { texture = "test:missing.png" }
            val shader = UiFilterEffect.Shader("test:shader", textures = mapOf("a.b" to "test:fallback.png"))
            val mask = UiFilterMask(UiFilterMask.Input.Image(TextureSource.Asset("test:mask.png")))
            val filter = icon.addComponent<UiFilter> { effect = shader; this.mask = mask }
            val background = icon.addComponent<UiBackground>()
            SceneStyleModifiers.write(background, UiProps.Background, UiPaint.Image("test:base.png"))
            val solid = background.edited { SceneStyleModifiers.write(this, UiProps.Background, UiPaint.Color(Color.WHITE)) }
            assertFalse("background" in ComponentFields.keyableChanges(background, solid))
            assertFalse(ComponentFields.animatable(filter).any { it.name == "effect.name" })
            val fit = ComponentFields.readDiscrete(image.edited { fit = UiImageFit.COVER }, "fit")!!
            val link = step(output)
            fun track(component: Component, field: String, value: DiscreteValue): PropertyAnimationTrack {
                assertTrue(ComponentFields.animatable(component).any { it.name == field }, field)
                return PropertyAnimationTrack(SceneAddress.self("screen", "icon"), component.componentId, field,
                    discrete = listOf(DiscreteKey(0.5f, value)))
            }
            val asset = AnimationAsset(properties = listOf(
                track(background, "background", link), track(image, "texture", link), track(image, "fit", fit),
                track(filter, "effect.textures.a%2Eb", link), track(filter, "mask.input.source", link),
            ))
            val loaded = AnimationFormat.read(AnimationFormat.write(asset))
            assertEquals(asset, loaded)
            val moved = loaded.relocated(listOf("monitor"), listOf("room", "monitor"))
            val relocated = moved.properties.first().discrete.single().value.decode(TextureSource.serializer())
            assertEquals(listOf("room", "monitor"), (relocated as TextureSource.Output).target.node.path)
            val player = AnimationScenePlayer()
            fun apply(time: Float, animation: AnimationAsset = loaded) =
                player.apply(root, null, listOf(AnimationMoment(animation, time, 1f)))
            apply(0.5f)
            assertEquals(link, ComponentFields.readDiscrete(background, "background"))
            assertSame(provider, image.provider?.resolve(icon))
            assertEquals(UiImageFit.COVER, image.fit)
            assertEquals(output, (filter.effect as UiFilterEffect.Shader).source("a.b"))
            assertEquals(output, filter.mask?.provider)
            apply(0.2f)
            assertEquals("test:missing.png", image.texture)
            assertNull(image.provider)
            assertEquals(UiImageFit.CONTAIN, image.fit)
            assertEquals(shader, filter.effect)
            assertEquals(mask, filter.mask)
            apply(1f, AnimationAsset(properties = listOf(track(image, "texture", step(icon.textureSource(surface))))))
            assertNull(image.provider)
            player.clear()
        }
    }
}
