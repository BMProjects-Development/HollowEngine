package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeAnimationDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TimelineController
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TimelineKeys
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.sounds.MediaSource
import java.util.UUID
import kotlin.test.*

class AudioEditsTest {
    private val clip = AudioPlacement(MediaSource.File("music.wav"), start = 2f, trimIn = 1f, length = 3f)
    private val original = AnimationAsset(duration = 6f, audio = listOf(AnimationAudioTrack(clips = listOf(clip))))

    @Test
    fun `split preserves the phase and trim of a looped selection`() {
        for (period in listOf(null, 0.75f)) {
            val source = clip.copy(loopLength = period)
            val (left, right) = source.split(3.25f)
            assertEquals(left.end, right.start)
            assertEquals(clip.end, right.end)
            assertEquals(source.position(1.25f), right.position(0f))
            assertNotEquals(left.id, right.id)
        }
    }

    @Test
    fun `sound visibility applies to every owner and its volume envelope together`() {
        val actor = SceneAddress.external(UUID.randomUUID(), "Head")
        val data = original.withSound(AnimationAudioTrack(actor),
            clip.copy(id = "speech", volumeCurve = listOf(CurveKey(0f, 1f))))
        val session = AnimationTimelineSession(HollowIdeAnimationDocument(AnimationFormat.write(data))) { null }
        session.sync()
        val listing = session.listing
        val envelope = session.timeline.allProperties().first { it.id == "audio|speech" }
        listing.toggleScope(AUDIO)
        assertTrue(session.audio.lanes.none { it.isShown })
        assertFalse(envelope.isListed)
        assertTrue(session.clips.rootLane.isShown)
        listing.toggleScope(AUDIO)
        assertTrue(session.audio.lanes.all { it.isShown })
        assertTrue(envelope.isListed)
        listing.activeScope = AUDIO
        assertFalse(session.clips.rootLane.isShown)
        assertEquals(2, session.timeline.allShownLanes().size)
    }

    @Test
    fun `filtering by actor keeps only its sound lane and gain envelope`() {
        val actor = SceneAddress.external(UUID.randomUUID(), "Head")
        val keys = listOf(CurveKey(0f, 1f), CurveKey(1f, 0.5f))
        val data = AnimationAsset(duration = 6f)
            .withSound(AnimationAudioTrack(), clip.copy(volumeCurve = keys))
            .withSound(AnimationAudioTrack(actor), clip.copy(id = "speech", volumeCurve = keys))
        val session = AnimationTimelineSession(HollowIdeAnimationDocument(AnimationFormat.write(data))) { null }
        session.sync()
        session.listing.activeScope = AUDIO
        session.listing.onlySelected = true
        session.listing.select(actor.path, emptyList(), external = actor)
        assertEquals(actor, session.audio.target(session.audio.lanes.single { it.isShown }))
        val shown = session.timeline.groups.flatMap { it.properties }.filter { it.isListed }
        assertEquals("audio|speech", shown.single().id)
    }

    @Test
    fun `audition controls do not edit the document and removing a soloed owner restores the mix`() {
        val actor = SceneAddress.external(UUID.randomUUID())
        val extra = clip.copy(id = "footstep")
        val doc = HollowIdeAnimationDocument(AnimationFormat.write(original.withSound(AnimationAudioTrack(actor), extra)))
        val session = AnimationTimelineSession(doc) { null }.apply { sync() }
        val revision = doc.revision
        val root = SceneAddress.self()
        session.audio.toggleSolo(actor)
        assertFalse(session.audio.audible(root))
        assertTrue(session.audio.audible(actor))
        session.audio.toggleMute(actor)
        assertFalse(session.audio.audible(actor))
        assertEquals(revision, doc.revision)
        session.audio.edit { it.withoutSounds(setOf(extra.id)) }
        assertTrue(session.audio.audible(root))
    }

    @Test
    fun `preview keeps all elapsed cycles and distinguishes scrubbing from a wrap`() {
        val timeline = TimelineController()
        timeline.workAreaEnd = 0.25f
        timeline.isPlaying = true
        timeline.onUpdate(0.625f)
        assertEquals(2, timeline.loopCount)
        assertEquals(0.125f, timeline.currentTime)
        assertEquals(0, timeline.seekGeneration)
        timeline.applyCurrentTime(0f)
        assertEquals(1, timeline.seekGeneration)
        assertEquals(2, timeline.loopCount)
    }

    @Test
    fun `shortening either edge through the other fade yields valid audio and dragging back restores it`() {
        val session = AnimationTimelineSession(HollowIdeAnimationDocument(AnimationFormat.write(original))) { null }
        session.sync()
        val segment = session.audio.lanes.single().segments.single()
        for (start in listOf(true, false)) {
            segment.length = 0.125f
            segment.setFades(1f, 0.5f, editingStart = start)
            val shortened = clip.edited(segment)
            assertEquals(if (start) 0f else 0.125f, shortened.playback.fadeIn)
            assertEquals(if (start) 0.125f else 0f, shortened.playback.fadeOut)
            segment.length = 3f
            segment.setFades(1f, 0.5f, editingStart = start)
            assertEquals(1f, segment.fadeIn)
            assertEquals(0.5f, segment.fadeOut)
        }
    }

    @Test
    fun `editing and pasting creates layers under the same owner and preserves external addresses`() {
        val owner = SceneAddress.external(UUID.randomUUID(), "Hand")
        val doc = HollowIdeAnimationDocument(AnimationFormat.write(original.moveSound(clip.id, owner)))
        val session = AnimationTimelineSession(doc) { null }.apply { sync() }
        val lane = requireNotNull(session.audio.laneFor(owner))
        session.timeline.selectSegment(lane, lane.segments.single())
        assertTrue(TimelineKeys.handle(session.timeline, GLFW.GLFW_KEY_C, GLFW.GLFW_MOD_CONTROL))
        session.timeline.applyCurrentTime(3f)
        assertTrue(TimelineKeys.handle(session.timeline, GLFW.GLFW_KEY_V, GLFW.GLFW_MOD_CONTROL))
        val track = doc.animation.audio.single()
        assertEquals(owner, track.target)
        assertEquals(listOf(0, 1), track.clips.map { it.row })
        assertEquals(listOf(2f, 3f), track.clips.map { it.start })
        assertEquals(2, track.clips.distinctBy { it.id }.size)
        session.timeline.segmentActions!!.delete(session.timeline.selectedSegments)
        assertEquals(listOf(clip), doc.animation.audio.single().clips)
    }
}
