package ru.hollowhorizon.hollowengine.client.ui.ide.timeline

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TimelineRecordTest {
    @Test
    fun `recording adjacent high fps frames keeps the previous value and subframe keys`() {
        val timeline = TimelineController()
        val property = timeline.addProperty(listOf("node"), AnimProperty("size", "Size", FloatPropertyType(), 1f))
        val curve = property.curves.single()
        val offGrid = 0.0002f
        curve.keyframes.add(Keyframe(offGrid, 3f))
        timeline.applyCurrentTime(1f / 120f)
        timeline.recordKeys(property, mapOf(0 to 4f))
        timeline.applyCurrentTime(2f / 120f)
        timeline.recordKeys(property, mapOf(0 to 6f))
        assertEquals(listOf(offGrid, 1f / 120f, 2f / 120f), curve.keyframes.map { it.time })
        assertEquals(listOf(3f, 4f, 6f), curve.keyframes.map { it.value })
    }

    @Test
    fun `clone drag preserves offsets at the end and does not commit a collision`() {
        val timeline = TimelineController()
        val property = timeline.addProperty(listOf("node"), AnimProperty("size", "Size", FloatPropertyType(), 0f))
        val curve = property.curves.single()
        val first = timeline.setKey(curve, 1f, 2f)
        val second = timeline.setKey(curve, 1.5f, 3f)
        timeline.select(listOf(first, second), false)
        assertTrue(timeline.beginCloneDrag(first, true))
        timeline.applyCurveDrag(0.5f, 1f)
        timeline.endKeyframeDrag()
        assertEquals(listOf(first, second), curve.keyframes.toList())
        assertTrue(timeline.beginCloneDrag(first, true))
        timeline.applyCurveDrag(12f, 1f)
        timeline.endKeyframeDrag()
        assertEquals(listOf(9.5f to 3f, 10f to 4f), timeline.selectedKeyframes.map { it.time to it.value })
        timeline.copySelectedKeyframes()
        timeline.pasteKeyframes(10f)
        assertEquals(4, curve.keyframes.size)
    }

    @Test
    fun `the first key recorded away from the start keeps what the value was at zero`() {
        val timeline = TimelineController()
        val property = timeline.addProperty(listOf("node"), AnimProperty("size", "Size", FloatPropertyType(), 1f))
        timeline.applyCurrentTime(2f)

        timeline.recordKeys(property, mapOf(0 to 5f), previous = floatArrayOf(3f))

        val keys = property.curves[0].keyframes.map { it.time to it.value }
        assertEquals(listOf(0f to 3f, 2f to 5f), keys)
    }

    @Test
    fun `recording where a key already is replaces it, and the rest of the curve stays`() {
        val timeline = TimelineController()
        val property = timeline.addProperty(listOf("node"), AnimProperty("size", "Size", FloatPropertyType(), 1f))
        timeline.applyCurrentTime(2f)
        timeline.recordKeys(property, mapOf(0 to 5f), previous = floatArrayOf(3f))

        timeline.recordKeys(property, mapOf(0 to 8f), previous = floatArrayOf(0f))

        val keys = property.curves[0].keyframes.map { it.time to it.value }
        assertEquals(listOf(0f to 3f, 2f to 8f), keys)
    }
}
