package ru.hollowhorizon.hollowengine.client.render

import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderTickEvent

/** Render-thread storage can survive short gaps between effects and alternating camera views. */
@ClientOnly
object FrameStorage {
    private const val IDLE_FRAMES = 120L
    private val active = mutableSetOf<Entry>()

    internal class Entry(private val release: () -> Unit) {
        private var lastUse = Long.MIN_VALUE

        fun touch() {
            if (lastUse == Long.MIN_VALUE) active.add(this)
            lastUse = TickHandler.renderFrame
        }

        fun forget() {
            active.remove(this)
            lastUse = Long.MIN_VALUE
        }

        fun expire(frame: Long): Boolean {
            if (frame - lastUse < IDLE_FRAMES) return false
            lastUse = Long.MIN_VALUE
            release()
            return true
        }
    }

    @SubscribeEvent
    fun endFrame(event: RenderTickEvent.Post) {
        if (active.isEmpty()) return
        val frame = TickHandler.renderFrame
        active.removeIf { it.expire(frame) }
    }
}
