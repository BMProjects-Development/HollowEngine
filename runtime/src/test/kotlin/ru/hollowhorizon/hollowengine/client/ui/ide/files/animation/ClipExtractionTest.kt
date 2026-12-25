package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import org.junit.jupiter.api.io.TempDir
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AuthoredAnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileTree
import ru.hollowhorizon.hollowengine.client.ui.ide.files.EmbeddedSceneDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeAnimationDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeVfxDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.SceneAnimationHost
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.SceneEditorFixture
import ru.hollowhorizon.hollowengine.client.ui.inspector.EditorAssetRegistry
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.files.EngineAssets
import java.util.UUID
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.models.AnimationPlayMode
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*

class ClipExtractionTest : SceneEditorFixture() {
    private val camera = SceneAddress.self("rig", "camera")
    private val x = TrackCurve(keys = listOf(
        CurveKey(0f, 4f, outTime = 3f, outValue = 15f),
        CurveKey(3f, 6f, inTime = -2f, inValue = 4f, outTime = 1f, outValue = -3f),
        CurveKey(6f, 8f, inTime = -0.75f, inValue = 5f),
    ))
    private val y = TrackCurve(1, keys = listOf(CurveKey(0f, 20f, CurveInterpolation.LINEAR), CurveKey(6f, 60f)))
    private val source = AnimationAsset(
        duration = 6f,
        nodes = listOf(NodeAnimationTrack("camera", NodeTrackProperty.POSITION, listOf(x, y), target = camera)),
    )
    private val range = ClipSelection(2f, 5f, mapOf(0 to mapOf(0 to setOf(1))), emptyMap())
    private fun saved(asset: AnimationAsset) = AnimationFormat.read(AnimationFormat.write(asset))

    @Test
    fun `whole axes keep cubic handles and other channels without leaving a terminal pose`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val root = scene.create("stage")
            val node = root.create("rig").create("camera")
            val target = PoseTarget.forHierarchy(root)
            val index = assertNotNull(target.nodeIndex(node))
            val asset = source.copy(nodes = source.nodes + source.nodes.single().copy(property = NodeTrackProperty.ROTATION))
            val result = range.copy(start = 0f, end = 6f, nodes = listOf(0, 1).associateWith { mapOf(0 to setOf(0, 1, 2)) }).extract(asset, "test:pose_part.anim")
            AnimationAssets.put(result.placement.clip, saved(result.clip))
            val parent = saved(result.parent)
            assertEquals(6f, result.clip.duration)
            assertEquals(x, result.clip.nodes.first().curves.single())
            assertTrue(parent.nodes.all { it.curves == listOf(y) })
            assertEquals(camera, result.clip.nodes.first().target)
            assertEquals(y, parent.nodes.first().curves.last())
            fun pose(asset: AnimationAsset, time: Float) = assertNotNull(
                AuthoredAnimationClip("test", asset).samplePose(target, time, target.poseNodesByIndex.keys)[index])
            for (i in 0..120) {
                val time = i / 20f
                val before = pose(asset, time)
                val after = pose(parent, time)
                assertEquals(before.translation!!.x, after.translation!!.x, 0.0005f, "time $time")
                assertEquals(before.translation!!.y, after.translation!!.y, 0.0001f)
                assertEquals(1f, before.rotation!!.dot(after.rotation!!), 0.0001f)
            }
        }
    }

    @Test
    fun `primary timeline shares scene undo and survives switching to a companion without autosaving over the owner`(
        @TempDir dir: Path,
    ) = editor {
        val path = "assets/test/cutscenes/intro.cut"
        val file = dir.resolve(path)
        Files.createDirectories(file.parent)
        val bytes = prefabDocument.encode()
        Files.write(file, bytes)
        val companion = dir.resolve("$path.hemeta/gesture.anim")
        Files.createDirectories(companion.parent)
        Files.write(companion, AnimationFormat.write(source))
        val content = EmbeddedSceneDocument.Content(prefabDocument.prefab, AnimationAsset(duration = 4f), Unit)
        val doc = object : EmbeddedSceneDocument<Unit>(content, "intro", bytes) {
            override fun readContent(bytes: ByteArray) = content
            override fun writeContent(content: Content<Unit>) = AnimationFormat.write(content.animation)
        }
        doc.use {
            val hierarchy = doc.prefabDocument
            val vfx = HollowIdeVfxDocument(hierarchy)
            val host = SceneAnimationHost(path, hierarchy, preview, dir)
            try {
                host.bindPrimary(doc)
                host.refreshOptions()
                val primary = host.options.single { it.embedded }
                host.select(primary)
                assertSame(doc.timeline, host.document)
                doc.timeline.edit { it.copy(duration = 7f) }
                assertTrue(vfx.shiftNode(hierarchy.root.child("label")!!.address, -1))
                assertEquals("label", hierarchy.root.children.first().name)
                host.select(host.options.single { it.isCompanion })
                host.select(primary)
                assertEquals(7f, host.document!!.animation.duration)
                assertContentEquals(bytes, Files.readAllBytes(file))
                assertTrue(doc.history.undo())
                assertEquals("target", hierarchy.root.children.first().name)
                assertTrue(doc.isModified)
                assertTrue(doc.history.undo())
                assertFalse(doc.isModified)

                val placement = AnimationClipPlacement(clip = "test:gesture.anim", length = 2f)
                doc.timeline.edit { it.copy(clips = listOf(placement)) }
                doc.history.clear()
                val child = SceneEdit.Branch(hierarchy.root.address, "shot", null, ScenePrefab.empty())
                assertTrue(hierarchy.edit(child))
                doc.timeline.edit { it.copy(nodes = listOf(NodeAnimationTrack(
                    property = NodeTrackProperty.POSITION, target = SceneAddress.self("shot"), curves = listOf(x),
                ))) }
                host.session!!.clips.splitClip(placement.id, 1f)
                assertEquals(2, doc.timeline.animation.clips.size)
                assertTrue(doc.history.undo())
                assertEquals(listOf(placement), doc.timeline.animation.clips)
                assertTrue(doc.history.undo())
                assertTrue(doc.timeline.animation.nodes.isEmpty())
                assertTrue(doc.history.undo())
                assertNull(hierarchy.root.child("shot"))
            } finally {
                host.close()
            }
        }
    }

    @Test
    fun `an embedded clip extracts to its owner folder without writing raw animation over the document`(@TempDir root: Path) {
        val path = "assets/test/cutscenes/intro.cut"
        val doc = HollowIdeAnimationDocument(AnimationFormat.write(source))
        val file = root.resolve(path)
        Files.createDirectories(file.parent)
        val original = byteArrayOf(1, 2, 3)
        Files.write(file, original)
        val project = ClipProject(root, path, owner = path)
        val extracted = project.extract(doc, range, "take") {}
        val reference = extracted.placement.clip
        assertEquals("test:cutscenes/intro.cut#take.anim", reference)
        assertEquals(reference.substringBefore('#'), doc.animation.companionOwner)
        assertTrue(doc.history.undo())
        assertFalse(Files.exists(root.resolve("$path.hemeta/take.anim")))
        assertTrue(doc.history.redo())
        assertContentEquals(original, Files.readAllBytes(file))
        assertEquals(extracted.parent, doc.animation)
    }

    @Test
    fun `missing cyclic and reused channel placements never add a second pose`() {
        val a = "test:channel_cycle_a.anim"
        val b = "test:channel_cycle_b.anim"
        val insertion = range.extract(source, b)
        AnimationAssets.put(a, insertion.parent)
        AnimationAssets.put(b, insertion.clip.copy(clips = listOf(
            AnimationClipPlacement(clip = a, channelOverride = true, length = 3f),
            AnimationClipPlacement(clip = "test:absent.anim", channelOverride = true, length = 3f, row = 1),
        )))
        val sampled = insertion.parent.channelView(3f, false)
        assertEquals(source.nodes.single().valueAt(3f), sampled.nodes.single().valueAt(3f))
        val moments = mutableListOf<AnimationMoment>()
        AnimationNla.collectMoments(insertion.parent, 3f, 1f, null, false, moments)
        assertEquals(1, moments.size)
        assertEquals(source.nodes.single().valueAt(3f), moments.single().animation.nodes.single().valueAt(3f))
    }

    @Test
    fun `sparse picks at coincident times move only the selected keys without edge samples`() {
        val keys = listOf(CurveKey(2f, 2f), CurveKey(2f, 10f), CurveKey(3f, 12f), CurveKey(5f, 7f))
        val input = source.copy(nodes = listOf(source.nodes.single().copy(curves = listOf(x.copy(keys = keys)))))
        val result = range.copy(nodes = mapOf(0 to mapOf(0 to setOf(1, 3)))).extract(input, "test:sparse.anim")
        assertEquals(listOf(keys[0], keys[2]), result.parent.nodes.single().curves.single().keys)
        assertEquals(listOf(keys[1].copy(time = 0f), keys[3].copy(time = 3f)),
            result.clip.nodes.single().curves.single().keys)
    }

    @Test
    fun `extracting all keys before the end leaves the parent empty when the clip moves`() {
        val input = source.copy(duration = 10f)
        val moved = range.copy(start = 0f, end = 6f, nodes = mapOf(0 to mapOf(0 to setOf(0, 1, 2), 1 to setOf(0, 1))))
            .extract(input, "test:wave.anim")
        AnimationAssets.put(moved.placement.clip, saved(moved.clip))
        val parent = moved.parent.copy(clips = listOf(moved.placement.copy(start = 1f)))
        assertTrue(parent.nodes.isEmpty())
        assertTrue(parent.channelView(0f, false).nodes.isEmpty())
        assertTrue(parent.channelView(8f, false).nodes.isEmpty())
        assertEquals(input.nodes, moved.clip.nodes)
    }

    @Test
    fun `open clip and other unsaved documents protect the extracted file`(@TempDir root: Path) {
        val path = "assets/test/animations/take.anim"
        val doc = HollowIdeAnimationDocument(AnimationFormat.write(source))
        var tab: String? = path
        var used = false
        val project = ClipProject(root, path, open = { it == tab }, referenced = { used })
        assertFails { project.extract(doc, range, "part") {} }
        tab = null
        project.extract(doc, range, "part") {}
        tab = "assets/test/animations/part.anim"
        assertTrue(doc.history.undo())
        val part = root.resolve(tab)
        assertTrue(Files.exists(part))
        tab = null
        assertTrue(doc.history.redo())
        used = true
        assertTrue(doc.history.undo())
        assertTrue(Files.exists(part))
    }

    @Test
    fun `selected discrete values keep their local times through seek loop trim and stretch`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val root = scene.create("canvas")
            root.addComponent<UiSurface>()
            val label = root.create("label").addComponent<UiText> { text = "base" }
            fun key(time: Float, text: String) = DiscreteKey(time, AnimationValueTypes.discrete(text)!!)
            val track = PropertyAnimationTrack(SceneAddress.self("label"), label.componentId, "text",
                discrete = listOf(key(1f, "A"), key(3f, "old"), key(3f, ""), key(4f, "B"), key(5.5f, "C")))
            val asset = AnimationAsset(duration = 6f, properties = listOf(track))
            val result = range.copy(nodes = emptyMap(), properties = mapOf(0 to mapOf(0 to setOf(1, 2)))).extract(asset, "test:words.anim")
            AnimationAssets.put(result.placement.clip, saved(result.clip))
            val parent = saved(result.parent)
            assertEquals(listOf(key(1f, ""), key(2f, "B")), result.clip.properties.single().discrete)
            assertEquals(listOf(key(1f, "A"), key(5.5f, "C")), parent.properties.single().discrete)
            val player = AnimationScenePlayer()
            fun seek(time: Float, animation: AnimationAsset = parent): String {
                val moments = mutableListOf<AnimationMoment>()
                AnimationNla.collectMoments(animation, time, 1f, null, false, moments)
                player.apply(root, null, moments)
                return label.text
            }
            for (time in listOf(3.2f, 0f, 2f, 3f, 4f, 5f, 5.5f, 1f, 6f)) {
                assertEquals(seek(time, asset), seek(time), "time $time")
            }
            assertEquals("A", seek(5.1f))
            val repeated = parent.copy(clips = listOf(result.placement.copy(
                trimIn = 1f, speed = 2f, length = 4f, playMode = AnimationPlayMode.Loop,
            )))
            assertEquals("", seek(2f, repeated))
            assertEquals("B", seek(2.5f, repeated))
            assertEquals("A", seek(3f, repeated))
            player.clear()
            assertEquals("base", label.text)
        }
    }

    @Test
    fun `timeline selection extraction undo and redo are a single file operation`(@TempDir root: Path) {
        val owner = "assets/test/prefabs/stage.prefab"
        val path = "$owner.hemeta/take.anim"
        Files.createDirectories(root.resolve(path).parent)
        val doc = HollowIdeAnimationDocument(AnimationFormat.write(source))
        Files.write(root.resolve(path), doc.encode())
        val session = AnimationTimelineSession(doc) { null }
        session.sync()
        val property = session.timeline.allProperties().single { it.keyframes.size == 5 }
        val single = property.curves.first().keyframes[1]
        session.timeline.select(listOf(single), additive = false)
        val action = session.extraction
        action.project = ClipProject(root, path, owner)
        action.menu().single().onClick()
        action.create("approach", action.request!!.copy(start = 2f, end = 5f))
        val file = root.resolve("$owner.hemeta/approach.anim")
        assertTrue(Files.isRegularFile(file))
        val after = doc.animation
        assertEquals(1, doc.history.position)
        assertEquals(2f, after.clips.single().start)
        assertEquals(1, session.timeline.selectedSegments.size)
        assertEquals(listOf(x.copy(keys = listOf(x.keys[1].copy(time = 1f)))),
            AnimationFormat.read(Files.readAllBytes(file)).nodes.single().curves)
        assertEquals(listOf(x.keys.first(), x.keys.last()), after.nodes.single().curves.first().keys)
        assertTrue(doc.history.undo())
        assertFalse(Files.exists(file))
        assertEquals(source, doc.animation)
        assertTrue(doc.history.redo())
        assertEquals(after, doc.animation)
        assertTrue(Files.exists(file))
        val other = "modified".toByteArray()
        Files.write(file, other)
        assertTrue(doc.history.undo())
        assertContentEquals(other, Files.readAllBytes(file))
        assertEquals(source, doc.animation)
    }

    @Test
    fun `collisions and failed commits leave source and existing files intact`(@TempDir root: Path) {
        val doc = HollowIdeAnimationDocument(AnimationFormat.write(source))
        val project = ClipProject(root, "assets/test/animations/base.anim")
        val dir = Files.createDirectories(root.resolve("assets/test/animations"))
        val file = Files.writeString(dir.resolve("other.anim"), "other")
        assertFails { project.extract(doc, range, "other") {} }
        assertFails { project.extract(doc, range, "../unsafe") {} }
        assertFails { project.extract(doc, range, "take") { error("failed") } }
        assertFalse(Files.exists(dir.resolve("take.anim")))
        assertEquals("other", Files.readString(file))
        assertEquals(source, doc.animation)
        assertFalse(doc.history.canUndo)
    }

    @Test
    fun `cutscene companions are visible in the tree and load through both resource paths`() {
        val root = DirectoryManager.HOLLOW_ENGINE
        val owner = "assets/test/cutscenes/clip_test_${UUID.randomUUID()}.cut"
        val path = "$owner.hemeta/take.anim"
        val file = root.resolve(path)
        val id = animationId(path)
        Files.createDirectories(file.parent)
        try {
            Files.createFile(root.resolve(owner))
            Files.write(file, AnimationFormat.write(source))
            val tree = HollowIdeFileTree()
            tree.expandTo(path)
            assertTrue(tree.visible("").any { it.path == path })
            assertEquals(path, EditorAssetRegistry.resolveLocalProjectFile(id))
            for (client in listOf(true, false)) {
                AnimationAssets.invalidate(id)
                assertEquals(source, AnimationAssets.of(id, client))
            }
        } finally {
            AnimationAssets.invalidate(id)
            Files.deleteIfExists(file)
            Files.deleteIfExists(file.parent)
            Files.deleteIfExists(root.resolve(owner))
        }
    }

    @Test
    fun `saved parent and clip undo together without replacing another file on redo`(@TempDir root: Path) {
        val path = "assets/test/animations/base.anim"
        val file = root.resolve(path)
        Files.createDirectories(file.parent)
        val doc = HollowIdeAnimationDocument(AnimationFormat.write(source))
        val project = ClipProject(root, path)
        project.extract(doc, range, "take") {}
        Files.write(file, doc.encode())
        doc.markSaved()
        assertTrue(doc.history.undo())
        assertEquals(source, AnimationFormat.read(Files.readAllBytes(file)))
        val other = Files.writeString(file.resolveSibling("take.anim"), "later")
        assertFalse(doc.history.redo())
        assertEquals(source, doc.animation)
        assertEquals("later", Files.readString(other))
    }

    @Test
    fun `full clip extraction preserves base and edited weights on numeric component fields`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val canvas = scene.create("canvas")
            canvas.addComponent<UiSurface>()
            val view = canvas.create("view").addComponent<UiSceneView> { fov = 40f }
            val field = PropertyAnimationTrack(SceneAddress.self("view"), view.componentId, "fov", listOf(
                TrackCurve(keys = listOf(CurveKey(0f, 60f, CurveInterpolation.LINEAR), CurveKey(4f, 100f))),
            ))
            val asset = AnimationAsset(duration = 4f, properties = listOf(field))
            val result = ClipSelection(0f, 4f, emptyMap(), mapOf(0 to mapOf(0 to setOf(0, 1)))).extract(asset, "test:camera.anim")
            assertTrue(result.parent.properties.isEmpty())
            AnimationAssets.put(result.placement.clip, saved(result.clip))
            val player = AnimationScenePlayer()
            val parent = result.parent.copy(clips = listOf(result.placement.copy(weight = 0.5f)))
            fun seek(time: Float) {
                val moments = mutableListOf<AnimationMoment>()
                AnimationNla.collectMoments(parent, time, 1f, null, false, moments)
                player.apply(canvas, null, moments)
            }
            seek(2f)
            assertEquals(60f, view.fov)
            seek(2f)
            assertEquals(60f, view.fov)
            seek(4f)
            assertEquals(70f, view.fov)
            player.clear()
            assertEquals(40f, view.fov)
        }
    }

    @Test
    fun `prefab preview plays the extracted text without creating an animator layer`(@TempDir dir: Path) = editor {
        val owner = "assets/test/prefabs/actor.prefab"
        val path = "$owner.hemeta/take.anim"
        val label = root.child("label")!!
        val id = label.configEntry<UiButton>()!!.key
        val data = AnimationAsset(duration = 4f, properties = listOf(
            PropertyAnimationTrack(SceneAddress.self("label"), id, "label", discrete = listOf(
                DiscreteKey(1f, AnimationValueTypes.discrete("Hello")!!),
                DiscreteKey(2f, AnimationValueTypes.discrete("Goodbye")!!),
            )),
        ))
        Files.createDirectories(dir.resolve(path).parent)
        val before = prefabDocument.encode()
        Files.write(dir.resolve(owner), before)
        Files.write(dir.resolve(path), AnimationFormat.write(data))
        preview.sync(vfxDocument, owner)
        val host = SceneAnimationHost(owner, prefabDocument, preview, dir)
        try {
            host.refreshOptions()
            host.select(host.options.single())
            val session = host.session!!
            val timeline = session.timeline
            timeline.select(timeline.allProperties().single { it.keyframes.isNotEmpty() }.keyframes, additive = false)
            val action = session.extraction
            action.project = ClipProject(dir, path, owner, changed = host::refreshOptions)
            action.menu().single().onClick()
            action.create("greeting", action.request!!)
            assertEquals(2, host.options.size)
            assertEquals("take", host.activeOption!!.label)
            fun shown(time: Float): String {
                timeline.applyCurrentTime(time)
                host.stepPreview(0f)
                return preview.node(label.address)!!.componentOfType<UiButton>()!!.label
            }
            assertEquals("Hello", shown(1.7f))
            assertEquals("Goodbye", shown(2f))
            assertEquals("label", shown(0.5f))
            assertContentEquals(before, prefabDocument.encode())
            assertTrue(host.saveIfModified())
            assertTrue(prefabDocument.history.undo())
            assertEquals(data, host.document!!.animation)
            assertEquals(1, host.options.size)
            assertTrue(prefabDocument.history.redo())
            assertEquals("Hello", shown(1.5f))
        } finally {
            host.close()
        }
    }

    @Test
    fun `companion survives owner move and reuse protects it on undo`(@TempDir root: Path) {
        val path = "assets/test/cutscenes/market.cut.hemeta/main.anim"
        val doc = HollowIdeAnimationDocument(AnimationFormat.write(source))
        val project = ClipProject(root, path)
        val result = project.extract(doc, range, "approach") {}
        val loc = assertNotNull(AnimationAssets.locationOf(result.placement.clip))
        assertEquals("cutscenes/market.cut.hemeta/approach.anim", loc.path)
        EngineAssets.overrideProjectRoot(root).use {
            assertEquals(result.clip, AnimationAssets.of(result.placement.clip, client = false))
        }
        val moved = saved(doc.animation).relativeTo("test:cutscenes/shop.cut#main.anim")
        assertEquals("test:cutscenes/shop.cut#approach.anim", moved.clips.single().clip)
        Files.write(root.resolve("reused.anim"), doc.encode())
        assertTrue(doc.history.undo())
        assertTrue(Files.exists(root.resolve("assets/test/${loc.path}")))
    }
}
