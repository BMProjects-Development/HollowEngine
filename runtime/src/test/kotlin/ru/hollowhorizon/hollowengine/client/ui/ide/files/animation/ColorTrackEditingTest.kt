package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeAnimationDocument
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.scene.ComponentConfig
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSceneFixture
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSurface
import ru.hollowhorizon.hollowengine.common.utils.Color
import kotlin.test.*

class ColorTrackEditingTest : UiSceneFixture() {
    private val document = HollowIdeAnimationDocument(AnimationFormat.write(AnimationAsset(duration = 2f)))
    private val session = AnimationTimelineSession(document) { null }
    private val key = assertNotNull(session.addComponent(emptyList(), UiSurface(background = Color.WHITE)))

    private fun track(path: String, value: Float, editing: TrackEditing = TrackEditing()) =
        PropertyAnimationTrack(
            componentId = key.id, property = path, editing = editing,
            curves = listOf(TrackCurve(keys = listOf(CurveKey(value = value)))),
        )

    @Test
    fun `editing a color holds and records the existing scalar tracks without bypassing locks`() {
        val locked = TrackEditing(visible = false, locked = true)
        document.edit {
            it.copy(properties = listOf(track("background.red", 0.25f, locked), track("background.alpha", 0.5f)))
        }
        session.sync()
        val entry = assertNotNull(session.componentEntry(key))
        val original = document.animation
        assertTrue(session.isAnimated(key, "background"))
        session.editComponentSpec(key, entry, UiSurface(background = Color(r = 0.25f, a = 0.75f)))
        assertSame(original, document.animation)
        val held = session.shownSpec(key, entry.spec) as ComponentConfig
        assertEquals(Color(r = 0.25f, a = 0.75f), held["background"])

        session.timeline.isRecording = true
        session.editComponentSpec(key, entry, UiSurface(background = Color(r = 0.5f, a = 0.125f)))
        val saved = AnimationFormat.read(document.encode()).properties.associateBy { it.property }
        assertEquals(setOf("background.red", "background.alpha"), saved.keys)
        assertEquals(locked, saved.getValue("background.red").editing)
        assertEquals(0.25f, saved.getValue("background.red").curves.single().keys.single().value)
        assertEquals(0.125f, saved.getValue("background.alpha").curves.single().keys.single().value)
        assertFalse(session.hasHeldComponent(key))
    }

    @Test
    fun `a combined color and an older alpha track keep ownership of their channels`() {
        document.edit { it.copy(properties = listOf(track("background", 0.25f), track("background.alpha", 0.5f))) }
        session.sync()
        session.timeline.isRecording = true
        val entry = assertNotNull(session.componentEntry(key))
        session.recordComponentFields(key, entry.spec, UiSurface(background = Color(r = 0.5f, a = 0.75f)), listOf("background"))
        val saved = document.animation.properties.associateBy { it.property }
        val combined = saved.getValue("background").curves.single()
        assertEquals(0, combined.channel)
        assertEquals(0.5f, combined.keys.single().value)
        assertEquals(0.75f, saved.getValue("background.alpha").curves.single().keys.single().value)
        assertTrue(document.history.undo())
        assertEquals(0.25f, document.animation.properties.first().curves.single().keys.single().value)

        session.sync()
        session.keyPicked(emptyList(), key)
        val channels = document.animation.properties.single { it.property == "background" }.curves.map { it.channel }
        assertEquals(listOf(0, 1, 2), channels)
    }
}
