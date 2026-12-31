package ru.hollowhorizon.hollowengine.client.sounds

import net.minecraft.resources.ResourceLocation
import org.joml.Matrix4f
import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AuthoredAnimationClip
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.sounds.*
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.UUID
import kotlin.test.*

class AnimationAudioTest {
    private val bell = SoundSource.Event(ResourceLocation.parse("minecraft:block.bell.use"))
    private val step = AudioPlacement(bell, start = 0.25f)
    private val voice = AudioPlacement(MediaSource.Resource(ResourceLocation.parse("test:sounds/voice.ogg")),
        start = 0.5f, length = 2f, trimIn = 1f, playback = SoundPlayback(fadeIn = 0.5f, fadeOut = 0.5f))
    private fun sample(asset: AnimationAsset, time: Float, vararg spans: AudioSpan) =
        AnimationAudioFrame { true }.apply { sample(null, asset, time, 1f, 1f, spans.toList()) }.samples

    @Test
    fun `seeking drops skipped hits but keeps the first interval played after the jump`() {
        val cursor = AnimationAudioCursor()
        val hits = listOf(0f, 1.6f, 3.1f, 5f)
        fun advance(at: Float, loops: Int = 0) =
            cursor.advance(at, 8f, loops).flatMap { span -> hits.filter(span::crosses) }
        assertEquals(listOf(0f), advance(0.6f))
        cursor.seek(4.5f)
        assertTrue(advance(4.55f).isEmpty())
        assertEquals(listOf(5f), advance(5.2f))
        cursor.seek(1f)
        assertEquals(listOf(1.6f), advance(1.65f))
        cursor.seek(3.1f)
        assertTrue(advance(3.1f).isEmpty())
        assertEquals(listOf(5f, 0f), advance(0.1f, 1))
        cursor.reset()
        assertEquals(listOf(0f), advance(0f))
        assertTrue(advance(0f).isEmpty())
    }

    @Test
    fun `sound events and media keep separate identities across binary saves`() {
        val track = AnimationAudioTrack(SceneAddress.external(UUID.randomUUID(), "Head"), listOf(step, voice),
            followWeight = false, origin = AudioOrigin(SceneAddress.self("Head"), Vec3f(1f, 2f, 3f)))
        val asset = AnimationAsset(audio = listOf(track))
        assertEquals(asset, AnimationFormat.read(AnimationFormat.write(asset)))
        assertTrue(AnimationFormat.read(AnimationFormat.write(AnimationAsset.EMPTY)).audio.isEmpty())
    }

    @Test
    fun `a seek enters a trimmed fade without firing a past marker`() {
        val asset = AnimationAsset(audio = listOf(AnimationAudioTrack(clips = listOf(step, voice), volume = 0.5f)))
        val seek = sample(asset, 0.75f)
        assertEquals(0, seek.first().triggers)
        assertEquals(1.25f, seek.last().seconds)
        assertEquals(0.25f, seek.last().playback.volume)
        assertEquals(0.25f, sample(asset, 2.25f).last().playback.volume)
        assertEquals(1, sample(asset, 2.5f, AudioSpan(0f, 2.5f)).single().triggers)
        assertEquals(0, sample(asset, 0.25f, AudioSpan(0.25f, 0.25f)).single().triggers)
    }

    @Test
    fun `nested placements preserve loops and use the actual NLA weights independently of audio rows`() {
        val nested = AnimationAsset(duration = 1f, audio = listOf(
            AnimationAudioTrack(clips = listOf(step), volume = 0.8f),
        ))
        fun placement(name: String, weight: Float, follow: Boolean) = AnimationClipPlacement(
            id = name, clip = name, length = 2f, row = if (follow) 0 else 1, speed = 2f, weight = weight,
        ).bound(null, AuthoredAnimationClip(name, nested.copy(audio = listOf(nested.audio.single().copy(followWeight = follow)))))
        val asset = AnimationAsset(clips = listOf(placement("a", 0.25f, true), placement("b", 0.4f, false)))
        val sounds = sample(asset, 1.2f, AudioSpan(0f, 1.2f, true))
        assertEquals(listOf(3, 3), sounds.map { it.triggers })
        assertEquals(listOf(0.2f, 0.8f), sounds.map { it.playback.volume })
        assertNotEquals(sounds[0].key, sounds[1].key)
    }

    @Test
    fun `an event at zero is emitted once at loop boundaries and never on holding a pose`() {
        val placement = AnimationClipPlacement(clip = "walk", length = 2f)
        fun hits(span: AudioSpan) = buildList { span.nested(placement, 1f, ::add) }.count { it.crosses(0f) }
        assertEquals(1, hits(AudioSpan(0f, 0.5f, true)))
        assertEquals(1, hits(AudioSpan(0.5f, 1f)))
        assertEquals(0, hits(AudioSpan(1f, 1f)))
        assertEquals(0, hits(AudioSpan(1f, 2f)))
    }

    @Test
    fun `a cycle in authored clips cannot multiply the sound of one instance`() {
        val placement = AnimationClipPlacement(clip = "self")
        val nested = mutableListOf<AnimationClipPlacement>()
        val asset = AnimationAsset(duration = 1f, audio = listOf(AnimationAudioTrack(clips = listOf(step))), clips = nested)
        nested += placement.bound(null, AuthoredAnimationClip("self", asset))
        assertEquals(1, sample(asset, 0.6f, AudioSpan(0f, 0.6f)).single().triggers)
    }

    @Test
    fun `standalone preview uses the editor eye and rotates world directions into view space`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val listener = CameraAudio.preview(scene) {
                Matrix4f().setLookAt(4f, 2f, 3f, 3f, 2f, 3f, 0f, 1f, 0f)
            }.single()
            assertEquals(4.0, listener.position.x, 1e-6)
            assertEquals(2.0, listener.position.y, 1e-6)
            assertEquals(3.0, listener.position.z, 1e-6)
            assertEquals(-1.0, listener.view.transform(Vector3d(-1.0, 0.0, 0.0)).z, 1e-6)
            assertTrue(CameraAudio.preview(scene, null).isEmpty())
        }
    }

    @Test
    fun `spatial audio follows the local bone and a missing target never leaks global audio`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val root = scene.create("Root")
            val head = root.create("Head")
            head.localTransform.translate(Vec3f(1f, 2f, 3f))
            val track = AnimationAudioTrack(SceneAddress.self("Head"), listOf(voice))
            fun frame(track: AnimationAudioTrack) = AnimationAudioFrame { true }.apply {
                sample(root, AnimationAsset(audio = listOf(track)), 1f, 1f, 1f, emptyList())
            }.samples
            assertEquals(2.0, frame(track).single().point?.y)
            assertEquals(0f, frame(track.copy(origin = AudioOrigin(SceneAddress.self("Lost")))).single().playback.volume)
            assertNull(frame(track.copy(origin = AudioOrigin())).single().point)
        }
    }
}
