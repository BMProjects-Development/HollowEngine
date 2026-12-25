package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.NbtIo
import net.minecraft.nbt.TagParser
import net.minecraft.world.level.ChunkPos
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor.CutsceneFileType
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor.CutsceneSceneDocument
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.migration.*
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.*
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.utils.nbt.save
import ru.hollowhorizon.hollowengine.common.utils.serialization.serialize
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.abs
import kotlin.test.*

class CutsceneUpgradeTest {
    private val path = "assets/test/cutscenes/intro.cut"

    companion object {
        private val registrations = mutableListOf<ExtensionHandle>()

        @BeforeAll @JvmStatic
        fun register() {
            for (type in listOf(UiSurface::class, UiImage::class, UiSize::class, SceneCamera::class, SceneEnvironment::class, ChildOf::class)) {
                if (ComponentRegistry.ofOrNull(type) == null) registrations += ComponentRegistry.registerAnnotated(type.java)
            }
        }

        @AfterAll @JvmStatic
        fun unregister() = registrations.asReversed().forEach { it.close() }
    }

    private fun fixture(mode: String, extension: String) =
        checkNotNull(javaClass.getResource("/cutscenes/v4-$mode.$extension")).readText()

    private fun source(mode: String): ByteArray {
        val tag = TagParser.parseTag(fixture(mode, "snbt"))
        return ByteArrayOutputStream().also { tag.save(it) }.toByteArray()
    }

    /** World poses and environment sampled from the v4 player before its removal. */
    private data class Frame(
        val seconds: Float, val position: Vec3f, val orientation: QuatF,
        val fov: Float, val time: Float, val weather: SceneWeather,
    )

    private fun frames(mode: String) = fixture(mode, "csv").trim().lines().drop(1).map { line ->
        val fields = line.split(',')
        val values = fields.dropLast(1).map(String::toFloat)
        Frame(values[0], Vec3f(values[1], values[2], values[3]), QuatF(values[4], values[5], values[6], values[7]),
            values[8], values[9], SceneWeather.valueOf(fields.last()))
    }

    @Test
    fun `seek and playback agree with the original camera between keys in both rotation modes`() {
        for (mode in listOf("euler", "quaternion")) {
            val bytes = source(mode)
            val migrated = CutsceneStorage.read(bytes, path)
            assertEquals(migrated, CutsceneStorage.read(bytes, path))
            val saved = CutsceneStorage.read(CutsceneStorage.encode(migrated), path)
            assertFalse(saved.playerBackground)
            assertEquals(TrackEditing(false, true), saved.animation.nodes.single {
                it.property == NodeTrackProperty.ROTATION
            }.editing)
            CutsceneRun(path, saved, context = SceneContext.CLIENT_DATA).use { run ->
                val node = run.root.child("Camera")!!
                val camera = node.componentOfType<SceneCamera>()!!
                assertNull(run.root.child("Environment"))
                val environment = assertNotNull(node.componentOfType<SceneEnvironment>())
                val tracks = saved.animation.properties.filter { it.componentId == environment.componentId }
                assertEquals(setOf("timeOfDay", "weather"), tracks.map { it.property }.toSet())
                assertTrue(tracks.all { it.target == SceneAddress.self("Camera") })
                assertEquals(SurfaceResolution(800, 600), camera.frameSize(800, 600, 2048))
                assertEquals(1, run.openView().frame(800f, 600f, 0).textureRequests.size)
                fun compare(expected: Frame) {
                    assertEquals(expected.seconds, run.seconds, 0.0001f)
                    val point = node.worldPosition()
                    assertEquals(expected.position.x, point.x.toFloat(), 0.0001f)
                    assertEquals(expected.position.y, point.y.toFloat(), 0.0001f)
                    assertEquals(expected.position.z, point.z.toFloat(), 0.0001f)
                    val actual = run.placement.rotation * node.worldTransform.getRotation()
                    assertEquals(1f, abs(actual.dot(expected.orientation)), 0.00001f, "$mode at ${run.seconds}")
                    assertEquals(expected.fov, camera.fov, 0.001f)
                    assertTrue(environment.overrideTime)
                    assertEquals(expected.time, environment.timeOfDay, 0.01f)
                    assertEquals(expected.weather, environment.weather)
                }
                val samples = frames(mode)
                for (frame in samples.dropLast(1)) {
                    run.advance(frame.seconds - run.seconds)
                    compare(frame)
                }
                for (frame in samples.asReversed()) {
                    run.seek(frame.seconds)
                    compare(frame)
                }
            }
        }
    }

    @Test
    fun `an unedited legacy tab is clean and its first write preserves the original`(@TempDir dir: Path) {
        val bytes = source("quaternion")
        val target = Files.write(dir.resolve("intro.cut"), bytes)
        val file = CutsceneFileType.open(path, bytes)
        assertIs<CutsceneSceneDocument>(file.document).use { doc ->
            assertNull(doc.error)
            assertFalse(doc.isModified)
            assertEquals(1, dir.toFile().listFiles()!!.size)
            doc.setPlayerBackground(true)
            val saved = doc.autosaveSnapshot()!!.encode()
            val tag = DataInputStream(saved.inputStream()).use { NbtIo.read(it) }
            assertEquals(5, tag.getInt("version"))
            assertFalse(tag.contains("name"))
            assertTrue(CutsceneStorage.read(saved, path).playerBackground)
            CutsceneStorage.preserveOriginal(target, bytes)
            Files.write(target, saved)
            CutsceneStorage.preserveOriginal(target, saved)
            assertContentEquals(bytes, Files.readAllBytes(dir.resolve("intro.cut.v4.bak")))
            assertEquals(2, dir.toFile().listFiles()!!.size)
        }
    }

    @Test
    fun `animated bone constraint blends from the current pose on playback and repeated seeks`() {
        val asset = Scene(SceneContext.SERVER_DATA).use { scene ->
            val root = scene.create("cutscene")
            val hand = root.create("Arm").create("Hand")
            val target = root.create("Target")
            target.localTransform.translate(10f, 0f, 0f)
            val id = hand.attach(ChildOf(hand.targetAddressOf(target)))
            val address = SceneAddress.self("Arm", "Hand")
            fun ramp(end: Float) = listOf(TrackCurve(keys = listOf(
                CurveKey(0f, 0f, CurveInterpolation.LINEAR), CurveKey(1f, end),
            )))
            CutsceneAsset(ScenePrefab.capture(root), AnimationAsset(duration = 2f,
                nodes = listOf(NodeAnimationTrack(target = address, property = NodeTrackProperty.POSITION, curves = ramp(4f))),
                properties = listOf(PropertyAnimationTrack(address, id, "weight", ramp(1f))),
            ))
        }
        CutsceneRun(path, asset, context = SceneContext.CLIENT_DATA).use { run ->
            val hand = run.root.child("Arm")!!.child("Hand")!!
            run.advance(0.5f)
            assertEquals(6.0, hand.worldPosition().x, 0.0001)
            for (t in listOf(1f, 0.5f, 0.5f, 0f, 0.25f, 0.75f)) {
                run.seek(t)
                assertEquals(4f * t * (1f - t) + 10f * t, hand.worldPosition().x.toFloat(), 0.0001f)
            }
        }
    }

    private inline fun <reified T : Any> legacy(version: Int, data: T): ByteArray {
        val tag = CompoundTag()
        tag.putInt("version", version)
        tag.put("data", NBTFormat.serialize(data))
        return ByteArrayOutputStream().also { tag.save(it) }.toByteArray()
    }

    @Test
    fun `older files pass through the tree decoder and newer files are read only`() {
        for (version in 1..2) {
            val asset = CutsceneStorage.read(legacy(version, LegacyCutsceneData(duration = 4f)), path)
            CutsceneRun(path, asset, context = SceneContext.CLIENT_DATA).use { run ->
                assertNull(run.root.child("Environment"))
                assertEquals(70f, run.root.child("Camera")!!.componentOfType<SceneCamera>()!!.fov)
            }
        }
        val layer = LayeredLayerData("active", curves = listOf(CutsceneCurveData("FOV", keyframes = listOf(CutsceneKeyData(0f, 52f)))))
        val property = LayeredPropertyData("float", layers = listOf(LayeredLayerData("off", weight = 0f), layer))
        val node = LayeredNodeData("camera.fov", "FOV", CutsceneNodeKind.PROPERTY, property = property)
        val asset = CutsceneStorage.read(legacy(3, LayeredCutsceneData(nodes = listOf(node))), path)
        assertEquals(52f, asset.animation.properties.single().curves.single().keys.single().value)
        val future = legacy(77, CutsceneData())
        assertIs<CutsceneSceneDocument>(CutsceneFileType.open(path, future).document).use { doc ->
            assertTrue(doc.readOnly)
            assertTrue("77" in doc.error.orEmpty())
            assertContentEquals(future, doc.encode())
        }
    }

    @Test
    fun `renamed lens keys remain editable and hidden channels stay muted`() {
        val lens = CutscenePropertyData("float", curves = listOf(
            CutsceneCurveData("Zoom", visible = false, keyframes = listOf(CutsceneKeyData(0f, 35f))),
        ))
        val node = CutsceneNodeData("camera.fov", "Zoom", CutsceneNodeKind.PROPERTY, property = lens)
        val asset = CutsceneStorage.read(legacy(4, CutsceneData(nodes = listOf(node))), path)
        val curve = asset.animation.properties.single().curves.single()
        assertFalse(curve.visible)
        assertEquals(35f, curve.keys.single().value)
        CutsceneRun(path, asset, context = SceneContext.CLIENT_DATA).use { run ->
            assertEquals(70f, run.root.child("Camera")!!.componentOfType<SceneCamera>()!!.fov)
        }
    }

    @Test
    fun `following a moving target changes chunk requests at a fixed playhead and preserves authored yaw`() {
        val data = CutsceneData(origin = CutsceneOrigin(120f, 60f, 50f, 47f))
        val asset = CutsceneStorage.read(legacy(4, data), path)
        val authored = asset.placement.offset
        val anchor = CutsceneAnchor(CutsceneAnchorKind.ENTITY, 17f, 70f, 32f, 30f,
            follow = true, rotate = false, hasFallbackPosition = true)
        val initial = CutsceneAnchors.place(authored, anchor, null)
        val moved = CutsceneBasis(-1.0, 40.0, 5.0)
        assertEquals(initial, CutsceneAnchors.place(authored, anchor.copy(kind = CutsceneAnchorKind.BLOCK), null))
        assertEquals(moved, CutsceneAnchors.place(authored, anchor.copy(kind = CutsceneAnchorKind.PLAYER, rotate = true), moved))
        CutsceneRun(path, asset, anchor = anchor, context = SceneContext.CLIENT_DATA, serverPlacement = initial).use { run ->
            CutsceneChunkPlan(asset, initial, false).use { plan ->
                assertEquals(setOf(ChunkPos(1, 2)), plan.centers(0f))
                run.follow(moved)
                assertEquals(moved.copy(rotation = authored.rotation), run.placement)
                assertEquals(-1.0, run.root.child("Camera")!!.worldPosition().x)
                assertEquals(setOf(ChunkPos(-1, 0)), plan.centers(0f, run.placement))
                run.follow(null)
                assertEquals(initial, run.placement)
            }
        }
    }

    @Test
    fun `v1 absolute positions and vector keys retain their world path and easing`() {
        val data = legacyCutscene(Vec3f(120f, 70f, -33f), Vec3f(130f, 72f, -30f), easing = "easeInOutCubic")
        val asset = CutsceneStorage.read(legacy(1, data), path)
        assertEquals(3, asset.animation.nodes.single().curves.size)
        CutsceneRun(path, asset, context = SceneContext.CLIENT_DATA).use { run ->
            val camera = run.root.child("Camera")!!
            assertEquals(120.0, camera.worldPosition().x, 0.001)
            run.seek(0.4f)
            assertTrue(camera.worldPosition().x < 121.5)
            run.seek(1f)
            assertEquals(125.0, camera.worldPosition().x, 0.2)
            run.seek(2f)
            val end = camera.worldPosition()
            assertEquals(130.0, end.x, 0.001)
            assertEquals(72.0, end.y, 0.001)
            assertEquals(-30.0, end.z, 0.001)
        }
    }

    @Test
    fun `v2 positions stay relative to the authored heading`() {
        val data = legacyCutscene(Vec3f(4f, 2f, 0f)).copy(anchor = LegacyAnchorData(7f, 64f, -9f, 90f))
        val asset = CutsceneStorage.read(legacy(2, data), path)
        CutsceneRun(path, asset, context = SceneContext.CLIENT_DATA).use { run ->
            val point = run.root.child("Camera")!!.worldPosition()
            assertEquals(7.0, point.x, 0.001)
            assertEquals(66.0, point.y, 0.001)
            assertEquals(-5.0, point.z, 0.001)
        }
    }

    @Test
    fun `a damaged tab keeps its bytes and a new document starts in v5`() {
        val damaged = byteArrayOf(1, 2, 3)
        CutsceneFileType.open(path, damaged).document.use { doc ->
            assertTrue(doc.readOnly)
            assertContentEquals(damaged, doc.encode())
            assertNull(doc.autosaveSnapshot())
        }
        CutsceneFileType.open(path, byteArrayOf()).document.use { doc ->
            assertFalse(doc.readOnly)
            assertTrue(doc.isModified)
            assertEquals(CutsceneTemplates.blank().animation, CutsceneStorage.read(doc.encode(), path).animation)
        }
    }

    private fun legacyCutscene(vararg positions: Vec3f, easing: String = "linear") = LegacyCutsceneData(
        name = "Legacy",
        duration = 2f,
        nodes = listOf(
            LegacyNodeData(
                id = "camera",
                name = "Camera",
                children = listOf(
                    LegacyNodeData(
                        id = "camera.position",
                        name = "Position",
                        track = LegacyTrackData(
                            type = "hollowengine:camera.position",
                            keyframes = positions.mapIndexed { index, position ->
                                LegacyKeyData(
                                    time = index * 2f,
                                    value = LegacyKeyframeSnapshot.Vec3fSnapshot(position.x, position.y, position.z),
                                    easing = easing,
                                )
                            },
                        ),
                    ),
                ),
            ),
        ),
    )
}
