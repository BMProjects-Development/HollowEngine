package ru.hollowhorizon.hollowengine.common.events.client.render

import ru.hollowhorizon.hollowengine.common.events.ClientEvent
import ru.hollowhorizon.hollowengine.common.events.factory.EventHandler

/** Sent after auxiliary cameras finish. A consumer always takes precedence over a replacement. */
class PlayerViewEvent : ClientEvent {
    private var replaced = false
    private var required = false

    internal val shouldRender get() = required || !replaced

    /** The presenter has a current image and supplies an opaque background for the entire viewport. */
    fun replacePlayerView() {
        replaced = true
    }

    fun requirePlayerView() {
        required = true
    }

    companion object : EventHandler<PlayerViewEvent>()
}
