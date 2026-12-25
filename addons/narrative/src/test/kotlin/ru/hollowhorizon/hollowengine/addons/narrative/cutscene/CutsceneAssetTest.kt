package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import ru.hollowhorizon.hollowengine.common.utils.math.Easing
import ru.hollowhorizon.hollowengine.common.scene.worldPosition
import net.minecraft.locale.Language
import net.minecraft.nbt.NbtIo
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.FormattedText
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.level.ChunkPos
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor.CutsceneSceneDocument
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.client.ui.DrawBoxCommand
import ru.hollowhorizon.hollowengine.client.ui.DrawTextCommand
import ru.hollowhorizon.hollowengine.client.ui.UiCommandRenderer
import ru.hollowhorizon.hollowengine.client.ui.style.UiPaint
import ru.hollowhorizon.hollowengine.client.ui.style.UiProps
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.files.EngineAssets
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.playback.*
import java.util.UUID
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.hud.HudLayerRegistry
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.test.*

class CutsceneAssetTest {
    private val path = "assets/test/cutscenes/intro.cut"
    private val location = "test:cutscenes/intro.cut"

    @Test
    fun `obsolete sections are ignored without synthesizing events`() {
        val animation = AnimationAsset(events = listOf(TimelineEvent(0.25f, "kept")))
        val tag = DataInputStream(AnimationFormat.write(animation).inputStream()).use { NbtIo.read(it) }
        tag.put("sections", ListTag().apply {
            add(CompoundTag().apply {
                putString("id", "removed")
                putFloat("start", 0.1f)
                putFloat("end", 0.4f)
            })
        })
        val bytes = ByteArrayOutputStream().also { NbtIo.write(tag, DataOutputStream(it)) }.toByteArray()
        val decoded = AnimationFormat.read(bytes)
        assertEquals(animation.events, decoded.events)
        val saved = DataInputStream(AnimationFormat.write(decoded).inputStream()).use { NbtIo.read(it) }
        assertFalse(saved.contains("sections"))
    }

    @Test
    fun `a different file or companion cannot replace the expected revision`(@TempDir directory: File) {
        val assetDir = directory.resolve("assets/test/cutscenes").apply { mkdirs() }
        val file = assetDir.resolve("intro.cut")
        val bytes = CutsceneStorage.encode(CutsceneAsset())
        file.writeBytes(bytes)
        val folder = assetDir.resolve("intro.cut.hemeta").apply { mkdir() }
        val clip = folder.resolve("one.anim")
        clip.writeText("a")
        EngineAssets.overrideProjectRoot(directory.toPath()).use {
            val revision = CutsceneStorage.resource(location, LogicalSide.SERVER).revision
            assertEquals(revision, CutsceneStorage.resource(location, LogicalSide.SERVER, revision).revision)
            clip.writeText("b")
            assertFailsWith<IllegalArgumentException> { CutsceneStorage.resource(location, LogicalSide.SERVER, revision) }
            clip.writeText("a")
            file.writeText("bad")
            assertFailsWith<IllegalArgumentException> { CutsceneStorage.resource(location, LogicalSide.SERVER, revision) }
        }
    }

    companion object {
        private val registrations = mutableListOf<ExtensionHandle>()

        @BeforeAll
        @JvmStatic
        fun register() {
            for (type in listOf(UiSurface::class, UiText::class, UiTextStyle::class, UiOpacity::class, UiSize::class,
                UiBox::class, UiRow::class, UiLayer::class, UiBackground::class, UiPadding::class, UiMargin::class,
                ChildOf::class, SceneReplacement::class, UiAlign::class, UiImage::class, SceneCamera::class, AudioListener::class, SceneEnvironment::class,
                SceneCameraVisibility::class, ScreenProjection::class)) {
                if (ComponentRegistry.ofOrNull(type) == null) registrations += ComponentRegistry.registerAnnotated(type.java)
            }
        }

        @AfterAll
        @JvmStatic
        fun unregister() = registrations.asReversed().forEach { it.close() }
    }

    private fun saved(asset: CutsceneAsset) = assertIs<CutsceneAsset>(CutsceneStorage.read(CutsceneStorage.encode(asset), path))
    private fun run(asset: CutsceneAsset, loop: Boolean = false) =
        CutsceneRun(path, asset, loop, context = SceneContext.CLIENT_DATA)

    @Test
    fun `a jump freezes only continuous channels and skips markers at the destination`() {
        val id = UUID.randomUUID()
        val prefab = Scene(SceneContext.SERVER_DATA).use { scene ->
            val root = scene.create("stage")
            root.create("lens").attach(SceneCamera(), id)
            ScenePrefab.capture(root)
        }
        val lens = SceneAddress.self("lens")
        fun curve(a: Float, b: Float) = listOf(TrackCurve(keys = listOf(
            CurveKey(0f, a, CurveInterpolation.LINEAR), CurveKey(2f, b),
        )))
        val asset = CutsceneAsset(prefab, AnimationAsset(
            duration = 2f,
            nodes = listOf(NodeAnimationTrack(target = lens, property = NodeTrackProperty.POSITION, curves = curve(0f, 20f))),
            properties = listOf(PropertyAnimationTrack(lens, id, "fov", curve(40f, 80f))),
            events = listOf(TimelineEvent(.2f, "skip"), TimelineEvent(1f, "go"), TimelineEvent(1.1f, "arrived")),
        ))
        run(asset).use { run ->
            val node = run.root.child("lens")!!
            val seen = mutableListOf<String>()
            run.onMarker = { seen += it.name }
            fun checkPose(x: Float) {
                assertEquals(x, node.localTransform.translation.x, 1e-4f)
                assertEquals(40f + 2f * x, node.componentOfType<SceneCamera>()!!.fov, 1e-4f)
            }
            assertFalse(run.jumpTo("missing", .5f))
            assertFailsWith<IllegalArgumentException> { run.seek(.5f, Float.NaN) }
            assertTrue(run.jumpTo("go", .5f, Easing.easeInQuad))
            assertEquals(1f, run.seconds)
            checkPose(0f)
            run.advance(.25f)
            checkPose(3.125f)
            assertEquals(listOf("arrived"), seen)
            run.seek(0f, .5f)
            checkPose(3.125f)
            run.paused = true
            run.advance(1f)
            checkPose(3.125f)
            run.paused = false
            run.advance(.25f)
            checkPose(2.8125f)
            run.advance(.25f)
            checkPose(5f)
            run.seek(1f)
            checkPose(10f)
        }
    }

    @Test
    fun `a camera without a texture consumer contributes audio until its volume reaches zero`() {
        val id = UUID.randomUUID()
        val prefab = Scene(SceneContext.SERVER_DATA).use { scene ->
            val root = scene.create("stage")
            val camera = root.create("ear")
            camera.attach(SceneCamera())
            camera.attach(AudioListener(), id)
            ScenePrefab.capture(root)
        }
        val gain = PropertyAnimationTrack(SceneAddress.self("ear"), id, "volume",
            listOf(TrackCurve(keys = listOf(CurveKey(0f, 1f), CurveKey(1f, 0f)))))
        val asset = saved(CutsceneAsset(prefab, AnimationAsset(properties = listOf(gain))))
        CutsceneChunkPlan(asset, CutsceneBasis(25.0, 0.0, 0.0), false).use { plan ->
            assertEquals(setOf(ChunkPos(1, 0)), plan.centers(0f))
            assertEquals(25.0, plan.listeners.single().x)
            assertTrue(plan.centers(1f).isEmpty())
            assertTrue(plan.listeners.isEmpty())
        }
    }

    @Test
    fun `server derives current and upcoming camera areas from the placed animated prefab`() {
        val movement = NodeAnimationTrack(
            target = SceneAddress.self("Camera"), property = NodeTrackProperty.POSITION,
            curves = listOf(TrackCurve(keys = listOf(
                CurveKey(0f, 0f, CurveInterpolation.CONSTANT), CurveKey(1f, 160f, CurveInterpolation.CONSTANT),
            ))),
        )
        val asset = saved(CutsceneTemplates.camera().copy(animation = AnimationAsset(duration = 2f, nodes = listOf(movement))))
        CutsceneChunkPlan(asset, CutsceneBasis(-0.25, 30.0, 49.0), loop = true).use { plan ->
            assertEquals(listOf(ChunkPos(-1, 3), ChunkPos(9, 3)), plan.centers(0f).toList())
            assertEquals(listOf(ChunkPos(9, 3), ChunkPos(-1, 3)), plan.centers(1.5f).toList())
            assertFailsWith<IllegalArgumentException> { plan.centers(Float.NaN) }
        }
    }

    @Test
    fun `camera readiness responds to arrivals and drops without polling or blocking indefinitely`() {
        val absent = ChunkPos(-1, 0)
        var reads = 0
        val gate = CameraChunkGate { reads++; it != absent }
        val views = setOf(ChunkPos(0, 0), ChunkPos(1, 0))
        var timeouts = 0
        fun ready(nanos: Long): Boolean {
            views.forEach(gate::request)
            return gate.ready(nanos) { timeouts++ }
        }
        assertFalse(ready(0))
        assertTrue(gate.waiting)
        assertFalse(ready(10_000_000_000L))
        assertFalse(gate.waiting)
        assertFalse(ready(11_000_000_000L))
        assertEquals(1, timeouts)
        gate.changed(absent, true)
        assertTrue(ready(12_000_000_000L))
        gate.changed(absent, false)
        assertFalse(ready(13_000_000_000L))
        assertTrue(gate.waiting)
        assertEquals(12, reads)
    }

    @Test
    fun `transition keeps both camera links while seeking the background parameter`() {
        val asset = saved(CutsceneTemplates.transition())
        run(asset).use { run ->
            val box = requireNotNull(run.root.child("Screen")?.child("View"))
            val background = requireNotNull(box.componentOfType<UiBackground>())
            for ((time, progress) in listOf(0f to 0f, 3f to 0.5f, 6f to 1f, 1f to 0f)) {
                run.seek(time)
                val paint = assertIs<UiPaint.Shader>(SceneStyleModifiers.read(background, UiProps.Background))
                assertEquals(progress, paint.material.arguments["Progress"])
                for ((input, camera) in listOf("ImageA" to "Day", "ImageB" to "Dusk")) {
                    assertSame(run.root.child(camera)?.componentOfType<SceneCamera>(), paint.material.providers.getValue(input).resolve(box))
                }
            }
        }
    }

    @Test
    fun `fullscreen template keeps camera settings and image output after save`() {
        val saved = saved(CutsceneTemplates.camera())
        assertFalse(saved.playerBackground)
        run(saved).use { run ->
            val camera = requireNotNull(run.root.child("Camera")?.componentOfType<SceneCamera>())
            assertNull(run.root.child("Environment"))
            val node = assertNotNull(camera.sceneObject)
            assertNotNull(node.componentOfType<SceneEnvironment>())
            assertNotNull(node.componentOfType<SceneCameraVisibility>())
            val image = requireNotNull(run.root.child("Screen")?.child("View"))
            val output = requireNotNull(image.componentOfType<UiImage>()?.provider)
            assertSame(camera, output.resolve(image))
            val frame = run.openView().frame(800f, 600f, 0L)
            assertEquals(1, frame.textureRequests.size)
        }
    }

    @Test
    fun `empty document has an independent lifetime and rejects newer formats`() {
        val asset = saved(CutsceneAsset())
        run(asset).use {
            it.paused = true
            it.advance(1f)
            assertEquals(0f, it.seconds)
            it.paused = false
            it.speed = 2f
            it.advance(asset.duration / 2f)
            assertEquals(CutsceneResult.COMPLETED, it.result)
            assertTrue(it.root.isRemoved)
        }
        val tag = DataInputStream(CutsceneStorage.encode(asset).inputStream()).use { NbtIo.read(it) }
        assertFalse(tag.contains("name"))
        tag.putInt("version", CutsceneStorage.VERSION + 1)
        val bytes = ByteArrayOutputStream().also { NbtIo.write(tag, DataOutputStream(it)) }.toByteArray()
        assertFailsWith<IllegalStateException> { CutsceneStorage.read(bytes, path) }
    }

    private fun CutsceneRun.state(): Triple<Boolean, String, Float?> {
        val surface = assertNotNull(root.child("Screen"))
        val caption = assertNotNull(surface.child("Caption"))
        val text = assertNotNull(caption.componentOfType<UiText>(true))
        assertTrue(text.translate)
        val opacity = assertNotNull(surface.child("Fade")?.componentOfType<UiOpacity>())
        return Triple(caption.enabled, text.text, SceneStyleModifiers.read(opacity, UiProps.Opacity))
    }

    @Test
    fun `letterbox leaves the middle eighty percent visible`() {
        val scene = Scene(SceneContext.SERVER_DATA).use { author ->
            val root = author.create("screen")
            root.attach(UiSurface())
            CutsceneTemplates.widget("letterbox").applyTo(root.create("bars"))
            ScenePrefab.capture(root)
        }
        run(CutsceneAsset(scene)).use { active ->
            val view = active.openView()
            for (height in listOf(180f, 420f)) {
                val frame = view.frame(640f, height, 0)
                val bars = UiCommandRenderer().collect(frame.root, frame.layout).filterIsInstance<DrawBoxCommand>()
                    .filter { it.rect.width == 640f && it.rect.height == height / 10f }
                assertEquals(listOf(0f, height * 0.9f), bars.map { it.rect.y }.sorted())
            }
        }
    }

    @Test
    fun `a world anchor places actors but leaves viewport coordinates unchanged`() {
        val anchor = CutsceneAnchor(kind = CutsceneAnchorKind.BLOCK, x = 20f, y = 64f, z = -32f, yaw = 90f)
        val asset = CutsceneTemplates.example()
        fun title(run: CutsceneRun): DrawTextCommand {
            run.seek(2.5f)
            val frame = run.openView().frame(320f, 180f, 0)
            return UiCommandRenderer().collect(frame.root, frame.layout).filterIsInstance<DrawTextCommand>().first()
        }
        val baseline = run(asset).use(::title)
        CutsceneRun(path, asset, anchor = anchor, context = SceneContext.CLIENT_DATA).use { active ->
            val actor = active.root.create("actor")
            actor.localTransform.translate(1f, 0f, 0f)
            val position = actor.worldPosition()
            assertEquals(20.0, position.x, 0.001)
            assertEquals(64.0, position.y, 0.001)
            assertEquals(-31.0, position.z, 0.001)
            assertEquals(baseline.rect, title(active).rect)
        }
    }

    @Test
    fun `visual replacement is optional reversible and animatable even when the original is gone`() {
        val original = CutsceneLandmark(UUID.randomUUID(), LandmarkKind.NPC)
        val row = BindingEntry(original, "Smith", null, "test:map", BodyState.UNLOADED, CutsceneBasis(6.0),
            source = ScenePrefab.empty(), rootName = "body")
        val blank = CutsceneAsset()
        CutsceneSceneDocument(path, blank, CutsceneStorage.encode(blank)).use { doc ->
            doc.refresh(CutsceneLocation("test:map", emptyMap()))
            assertTrue(doc.requestCopy(row))
            assertEquals("Smith", doc.bindings.pendingCopy?.suggestedName)
            assertTrue(doc.confirmCopy("Smith", true))
            assertNull(doc.bindings.pendingCopy)
            val stored = CutsceneStorage.read(doc.encode(), path)
            assertTrue(stored.participants.isEmpty())
            assertTrue(doc.history.undo())
            assertEquals(blank, doc.asset)
            assertTrue(doc.history.redo())
            assertEquals(stored, doc.asset)
            assertTrue(doc.requestCopy(row))
            assertEquals("Smith (2)", doc.bindings.pendingCopy?.suggestedName)
            assertFalse(doc.confirmCopy("Smith", true))
            doc.bindings.dismiss()
            val id = stored.scene.ops.filterIsInstance<PrefabOp.SetComponent>().single().id
            val track = PropertyAnimationTrack(SceneAddress.self("Smith"), id, ComponentFields.ENABLED_PROPERTY,
                listOf(TrackCurve(keys = listOf(CurveKey(0f, 1f), CurveKey(1f, 0f)))))
            run(stored.copy(animation = AnimationAsset(duration = 2f, properties = listOf(track)))).use { run ->
                val node = assertNotNull(run.root.child("Smith"))
                assertEquals(original.uuid, assertIs<SceneReplacement>(node.component(id)).original)
                assertTrue(node.componentEnabled(id))
                run.seek(1f)
                assertFalse(node.componentEnabled(id))
                run.seek(0f)
                assertTrue(node.componentEnabled(id))
            }
        }
    }

    @Test
    fun `a prop uses the final participant pose and a failed replacement leaves playback intact`() {
        val key = CutsceneLandmark(UUID.randomUUID(), LandmarkKind.NPC)
        val hand = SceneAddress.external(key.uuid, "Hand")
        val scene = Scene(SceneContext.CLIENT_DATA).use { stage ->
            val root = stage.create("stage")
            root.create("hammer").attach(ChildOf(hand))
            ScenePrefab.capture(root)
        }
        val channel = TrackCurve(keys = listOf(CurveKey(0f, 0f, CurveInterpolation.LINEAR), CurveKey(1f, 4f)))
        val track = NodeAnimationTrack(target = hand, property = NodeTrackProperty.POSITION, curves = listOf(channel))
        val asset = saved(CutsceneAsset(scene, AnimationAsset(duration = 1f, nodes = listOf(track)), participants = listOf(key)))
        Scene(SceneContext.CLIENT_DATA).use { external ->
            val actor = external.create("Smith")
            val bone = actor.create("Hand")
            val actors = mapOf(key.uuid to actor)
            CutsceneRun(path, asset, context = SceneContext.CLIENT_DATA, actors = actors).use { run ->
                run.advance(0.5f)
                val prop = run.root.child("hammer")!!
                assertEquals(2f, bone.worldTransform.m03, 0.001f)
                assertEquals(2f, prop.worldTransform.m03, 0.001f)
                val bad = asset.copy(animation = asset.animation.copy(nodes = listOf(track.copy(target = hand.child("Missing")))))
                assertFailsWith<IllegalArgumentException> {
                    CutsceneRun(path, bad, context = SceneContext.CLIENT_DATA, actors = actors)
                }
                CutsceneRun(path, asset, context = SceneContext.CLIENT_DATA, actors = actors, deferred = true).use { next ->
                    next.validateReplacement(run)
                    assertFailsWith<IllegalArgumentException> { next.activate(run, Float.NaN) }
                    assertEquals(2f, prop.worldTransform.m03, 0.001f)
                }
                run.advance(0.25f)
                assertEquals(3f, prop.worldTransform.m03, 0.001f)
                assertNull(run.result)
            }
            assertEquals(0f, bone.worldTransform.m03, 0.001f)
            assertFalse(actor.isRemoved)
        }
    }

    @Test
    fun `only advancing the run emits markers across seeks and loop boundaries`() {
        val asset = CutsceneAsset(animation = AnimationAsset(duration = 1f,
            events = listOf(TimelineEvent(0f, "start"), TimelineEvent(0.25f, "land"))))
        run(asset, true).use { run ->
            val markers = mutableListOf<String>()
            run.onMarker = { markers += it.name }
            run.advance(0.375f)
            assertEquals(listOf("start", "land"), markers)
            repeat(2) { run.openView().use { view -> view.frame(320f, 180f, 1L) } }
            run.seek(0.5f)
            run.paused = true
            run.advance(1f)
            assertEquals(2, markers.size)
            run.paused = false
            run.advance(0.75f)
            assertEquals(listOf("start", "land", "start", "land"), markers)
        }
    }

    @Test
    fun `seeking matches playback and two viewports share one sample without taking input`() {
        val asset = saved(CutsceneTemplates.example())
        run(asset, loop = true).use { playing ->
            val wide = playing.openView()
            val small = playing.openView()
            assertFalse(playing.state().first)
            playing.advance(1f)
            assertTrue(playing.state().first)
            playing.advance(1.25f)
            val midway = playing.state()
            assertEquals(0.5f, midway.third)
            playing.advance(0.25f)
            val frame = playing.state()
            assertEquals(1f, frame.third)
            assertNotEquals(midway.second, frame.second)
            run(asset).use { preview ->
                preview.seek(2.5f)
                assertEquals(frame, preview.state())
                preview.seek(4f)
                assertFalse(preview.state().first)
            }
            for ((view, width) in listOf(wide to 640f, small to 320f)) {
                val output = view.frame(width, 180f, 100000000L)
                val commands = UiCommandRenderer().collect(output.root, output.layout)
                val box = commands.indexOfFirst { it is DrawBoxCommand && it.rect.width == width && it.opacity == 1f }
                assertTrue(box >= 0)
                assertTrue(commands.indexOfFirst { it is DrawTextCommand } > box)
                assertNull(output.hitTest(20f, 20f))
            }
            wide.close()
            assertEquals(frame, playing.state())
            playing.advance(3.5f)
            assertEquals(1f, playing.seconds)
            assertTrue(playing.state().first)
            assertEquals(0f, playing.state().third)
        }
    }

    @Test
    fun `language and layer order belong to the presentation and authored hierarchy`() {
        val asset = saved(CutsceneTemplates.example())
        val reordered = asset.copy(scene = asset.scene.withOps(asset.scene.ops.sortedBy {
            when (it) {
                is PrefabOp.AddNode -> it.name == "Fade"
                is PrefabOp.SetComponent -> it.path.lastOrNull() == "Fade"
                else -> false
            }
        }))
        val original = Language.getInstance()
        try {
            for ((document, line) in listOf(asset to "At the gate", reordered to "У ворот")) {
                Language.inject(object : Language() {
                    override fun getOrDefault(key: String, fallback: String) =
                        if (key == "hollowengine.gui.ide.cutscene.next_caption") line else original.getOrDefault(key, fallback)
                    override fun has(key: String) = original.has(key) || key == "hollowengine.gui.ide.cutscene.next_caption"
                    override fun isDefaultRightToLeft() = false
                    override fun getVisualOrder(text: FormattedText) = original.getVisualOrder(text)
                })
                run(document).use { active ->
                    active.seek(2.5f)
                    val output = active.openView().frame(320f, 180f, 0)
                    val commands = UiCommandRenderer().collect(output.root, output.layout)
                    val text = commands.indexOfFirst { it is DrawTextCommand && it.text == line }
                    val box = commands.indexOfFirst { it is DrawBoxCommand && it.rect.width == 320f }
                    assertTrue(box >= 0 && text >= 0)
                    assertEquals(document === asset, text > box)
                }
            }
        } finally {
            Language.inject(original)
        }
    }

    @Test
    fun `moving the document only rebases its own companions`() {
        val owner = "test:cutscenes/old.cut"
        val other = "test:walk.anim"
        val clips = listOf(AnimationClipPlacement(clip = "$owner#intro.anim"), AnimationClipPlacement(clip = other))
        val moved = saved(CutsceneAsset(animation = AnimationAsset(clips = clips, companionOwner = owner)))
        assertEquals(listOf("$location#intro.anim", other),
            moved.animation.clips.map { it.clip })
    }

    @Test
    fun `bundled widgets mount under a surface and a HUD request only belongs to its view`() {
        val layer = ResourceLocation.parse("test:hotbar")
        val markers = List(3) { "marker-$it" }
        markers.forEach { HudLayerRegistry.hide(layer, it) }
        try {
            val prefab = Scene(SceneContext.SERVER_DATA).use { scene ->
                val root = scene.create("screen")
                root.attach(UiSurface())
                root.attach(ScreenProjection(hiddenLayers = setOf(layer)))
                CutsceneTemplates.widget("dialogue").applyTo(root.create("dialogue"))
                CutsceneTemplates.widget("letterbox").applyTo(root.create("bars"))
                ScenePrefab.capture(root)
            }
            run(saved(CutsceneAsset(prefab))).use { active ->
                assertNotNull(active.root.child("dialogue")?.child("Portrait")?.componentOfType<UiImage>())
                assertNotNull(active.root.child("bars")?.child("Top")?.componentOfType<UiBackground>())
                val preview = active.openView()
                val a = active.openView(gameHud = true)
                val b = active.openView(gameHud = true)
                a.close()
                for (id in markers) {
                    assertTrue(HudLayerRegistry.isHidden(layer))
                    HudLayerRegistry.releaseAll(id)
                }
                assertTrue(HudLayerRegistry.isHidden(layer))
                b.close()
                assertFalse(HudLayerRegistry.isHidden(layer))
                preview.close()
                active.close()
                assertEquals(CutsceneResult.CANCELLED, active.result)
            }
        } finally {
            markers.forEach(HudLayerRegistry::releaseAll)
        }
    }

    @Test
    fun `saving an earlier cutscene snapshot keeps subsequent timeline edits dirty`() {
        val asset = CutsceneTemplates.example()
        val bytes = CutsceneStorage.encode(asset)
        CutsceneSceneDocument(path, asset, bytes).use { doc ->
            assertNull(doc.error)
            assertFalse(doc.isModified)
            doc.timeline.edit { it.copy(duration = 8f) }
            val snapshot = assertNotNull(doc.autosaveSnapshot())
            doc.timeline.edit { it.copy(duration = 9f) }
            doc.markSaved(snapshot, snapshot.encode())
            assertTrue(doc.isModified)
            assertEquals(8f, CutsceneStorage.read(snapshot.encode(), path).duration)
            assertEquals(9f, CutsceneStorage.read(doc.encode(), path).duration)
            doc.markSaved()
            assertFalse(doc.isModified)
        }
    }
}
