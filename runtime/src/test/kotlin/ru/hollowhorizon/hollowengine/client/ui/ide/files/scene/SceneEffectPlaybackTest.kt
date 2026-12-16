package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.io.TempDir
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.ui.ide.files.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxPreviewState
import ru.hollowhorizon.hollowengine.client.ui.scene.ClientUiSceneView
import ru.hollowhorizon.hollowengine.client.vfx.SceneVfxEffects
import ru.hollowhorizon.hollowengine.client.vfx.registerVfxDescriptorsForTest
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.common.vfx.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*

class SceneEffectPlaybackTest : UiSceneFixture() {
    @Test
    fun `preview counts active emitters in the world and each nested view once`() {
        val registrations = registerVfxDescriptorsForTest()
        val preview = VfxPreviewState()
        val playback = SceneEffectPlayback(preview)
        try {
            Scene(ClientSceneContext()).use { scene ->
                val root = scene.create("demo")
                fun SceneObject.emitter(burst: Int) = create("fire").apply {
                    attach(VfxEmitterSpec(
                        emission = VfxEmission(rate = VfxValue.ZERO, burst = burst),
                        spawn = VfxSpawn(lifetime = VfxValue.Const(1f), speed = VfxValue.ZERO),
                    ))
                }
                val world = root.emitter(2)
                val hud = root.create("hud").apply { addComponent<UiSurface>() }
                val first = hud.create("first").apply { addComponent<UiSceneView>() }
                val second = hud.create("second").apply { addComponent<UiSceneView>() }
                first.emitter(3)
                second.emitter(5)
                preview.sync(root, "")
                playback.seek(scene, 0.1f) {}
                assertEquals(10, preview.liveParticles)
                first.enabled = false
                playback.seek(scene, 0.2f) {}
                assertEquals(7, preview.liveParticles)
                world.enabled = false
                preview.advanceBy(0f)
                assertEquals(5, preview.liveParticles)
            }
        } finally {
            playback.release()
            preview.close()
            registrations.asReversed().forEach { it.close() }
        }
    }

    @Test
    fun `rate keys let particles finish on playback and seek in a nested view`(@TempDir dir: Path) {
        val registrations = registerVfxDescriptorsForTest()
        try {
            val tracks = mutableListOf<PropertyAnimationTrack>()
            val bytes = Scene(SceneContext.SERVER_DATA).use { scene ->
                val root = scene.create("demo")
                root.addComponent<UiSurface>()
                val view = root.create("view")
                view.addComponent<UiSceneView>()
                for (space in VfxSimulationSpace.entries) {
                    val node = view.create(space.name)
                    val id = node.attach(VfxEmitterSpec(
                        space = space,
                        emission = VfxEmission(rate = VfxValue.ZERO, burst = 10),
                        spawn = VfxSpawn(lifetime = VfxValue.Const(1f), speed = VfxValue.ZERO),
                    ))
                    fun track(field: String, vararg points: Pair<Float, Float>) {
                        tracks += PropertyAnimationTrack(
                            target = root.targetAddressOf(node),
                            componentId = id,
                            property = field,
                            curves = listOf(TrackCurve(0, keys = points.map { (t, value) ->
                                CurveKey(t, value, CurveInterpolation.CONSTANT)
                            })),
                        )
                    }
                    track("emission.rate", 0f to 0f, 0.6f to 30f, 3.25f to 0f)
                    track("emission.burst", 0f to 0f)
                }
                ScenePrefab.capture(root).bytes()
            }
            val path = dir.resolve("fire.anim")
            Files.write(path, AnimationFormat.write(AnimationAsset(duration = 5f, properties = tracks)))
            HollowIdePrefabDocument(bytes).use { document ->
                val editor = SceneEditorState(document, HollowIdeVfxDocument(document), false)
                try {
                    editor.preview.sync(editor.vfxDocument, "")
                    val view = assertIs<ClientUiSceneView>(editor.preview.previewRoot!!.child("view")!!.childScope)
                    val effects = assertNotNull(view.extensionOrNull(SceneVfxEffects::class))
                    editor.animations.select(SceneAnimOption("fire", path.toString(), "test:fire.anim", true))
                    val timeline = assertNotNull(editor.animations.session).timeline
                    fun seek(time: Float): List<Int> {
                        timeline.applyCurrentTime(time)
                        editor.animations.stepPreview(0f)
                        val counts = effects.emitters.map { it.particles.count }
                        assertEquals(counts.sum(), editor.preview.liveParticles)
                        return counts
                    }
                    assertTrue(seek(0.5f).all { it == 0 })
                    val full = seek(3.2f)
                    assertEquals(VfxSimulationSpace.entries.size, full.size)
                    assertTrue(full.all { it in 29..31 }, full.toString())
                    val tail = seek(3.75f)
                    assertTrue(tail.all { it in 14..16 }, tail.toString())
                    view.prepare(view, 100, 100, 0f)
                    effects.updatePreview(4.9f, Vec3.ZERO)
                    assertEquals(tail.sum(), effects.particleCount)
                    assertTrue(seek(4.5f).all { it == 0 })
                    assertEquals(tail, seek(3.75f))
                    seek(0f)
                    timeline.isPlaying = true
                    repeat(225) { editor.animations.stepPreview(1f / 60f) }
                    assertEquals(tail, effects.emitters.map { it.particles.count })
                } finally {
                    editor.animations.close()
                    editor.ui.close()
                    editor.preview.close()
                }
            }
        } finally {
            registrations.asReversed().forEach { it.close() }
        }
    }
}
