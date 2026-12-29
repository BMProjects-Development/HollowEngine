package ru.hollowhorizon.hollowengine.common.media

import ru.hollowhorizon.hollowengine.api.VideoApi
import ru.hollowhorizon.hollowengine.api.VideoPlaybackOptions
import ru.hollowhorizon.hollowengine.common.sounds.MediaSource
import java.nio.file.Path
import kotlin.test.*

class SceneVideoPlaybackTest {
    private class Service : VideoApi {
        val players = mutableListOf<TestVideoPlayer>()

        override fun play(path: Path, options: VideoPlaybackOptions) = error("Expected embedded playback")

        override fun createPlayer(source: MediaSource, options: VideoPlaybackOptions) =
            TestVideoPlayer(source.externalForm(), options).also(players::add)
    }

    @Test
    fun missingServicePreservesTheClockAndReleasesSessionsAcrossReloads() {
        val source = "demo:videos/intro.mp4"
        val command = VideoPlayhead(seconds = 2.0, startedAt = 20, speed = 1.5f)
        SceneVideoPlayback(null).use { playback ->
            playback.apply(source, command, 20, false, 1f)
            assertNull(playback.player)

            val service = Service()
            assertTrue(playback.rebind(service))
            playback.apply(source, command, 60, false, 1f)
            val first = service.players.single()
            assertEquals(5.0, first.positionSeconds)
            assertTrue(first.playing)
            assertFalse(playback.rebind(service))
            assertSame(first, playback.player)

            assertTrue(playback.rebind(null))
            assertTrue(first.closed)
            assertTrue(first.listeners.isEmpty())
            assertNull(playback.player)

            val paused = VideoPlayhead(seconds = 8.0)
            playback.apply(source, paused, 100, false, 0.25f)
            val replacement = Service()
            assertTrue(playback.rebind(replacement))
            playback.apply(source, paused, 140, false, 0.25f)
            val resumed = replacement.players.single()
            assertEquals(8.0, resumed.positionSeconds)
            assertFalse(resumed.playing)
            assertEquals(0.25f, resumed.volume)
        }
    }

    @Test
    fun loopingAfterLateJoinWaitsForTheDurationAndDoesNotAdvanceAPausedPlayer() {
        val service = Service()
        val source = "demo:videos/loop.mp4"
        SceneVideoPlayback(service).use { playback ->
            playback.apply(source, VideoPlayhead(startedAt = 0), 300, true, 1f)
            val player = service.players.single()
            player.durationSeconds = 6.0
            player.notifyFrame()
            assertEquals(3.0, player.positionSeconds)
            playback.apply(source, VideoPlayhead(4.0), 320, true, 1f)
            player.ended = true
            player.notifyFrame()
            assertFalse(player.playing)
            assertEquals(4.0, player.positionSeconds)
        }
        assertTrue(service.players.single().closed)
    }
}
