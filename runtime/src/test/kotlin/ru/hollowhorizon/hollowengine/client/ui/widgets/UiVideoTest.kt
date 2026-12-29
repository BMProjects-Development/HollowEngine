package ru.hollowhorizon.hollowengine.client.ui.widgets

import androidx.compose.runtime.mutableStateOf
import ru.hollowhorizon.hollowengine.client.ui.DrawTextCommand
import ru.hollowhorizon.hollowengine.client.ui.HollowUiSurface
import ru.hollowhorizon.hollowengine.client.ui.UiCommandRenderer
import ru.hollowhorizon.hollowengine.client.ui.inspector.ComponentAvailabilityHint
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.media.TestVideoPlayer
import ru.hollowhorizon.hollowengine.common.media.VideoPlayerComponent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class UiVideoTest {
    @Test
    fun missingMediaExplainsBothTheEmptyTextureAndTheVideoPlaceholder() {
        val player = VideoPlayerComponent("demo:videos/intro.mp4")
        val expected = "hollowengine.gui.video.missing_addon".lang
        for (inspector in listOf(true, false)) {
            HollowUiSurface().use { surface ->
                surface.setContent {
                    if (inspector) ComponentAvailabilityHint(player) else Video(player.source)
                }
                val frame = surface.frame(480f, 160f, -1f, -1f, 0L)
                val messages = UiCommandRenderer().collect(frame.root, frame.layout)
                    .filterIsInstance<DrawTextCommand>().map { it.text }
                assertEquals(listOf(expected), messages)
            }
        }
    }

    @Test
    fun removingAnObserverKeepsSharedPlaybackAndOtherViewsAlive() {
        val player = TestVideoPlayer("demo:videos/intro.mp4")
        val firstVisible = mutableStateOf(true)
        var ended = 0
        HollowUiSurface().use { surface ->
            surface.setContent {
                if (firstVisible.value) Video(player, id = "first", controls = false) { ended++ }
                Video(player, id = "second", controls = false) { ended++ }
            }
            surface.frame(180f, 90f, -1f, -1f, 0L)
            assertEquals(2, player.listeners.size)
            firstVisible.value = false
            surface.frame(180f, 90f, -1f, -1f, 16_000_000L)
            assertEquals(1, player.listeners.size)
            assertFalse(player.closed)
            player.ended = true
            repeat(2) { player.notifyFrame() }
            assertEquals(1, ended)
        }
        assertEquals(0, player.listeners.size)
        assertFalse(player.closed)
    }
}
