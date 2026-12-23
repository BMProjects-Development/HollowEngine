package ru.hollowhorizon.hollowengine.common.events.client.render

import ru.hollowhorizon.hollowengine.common.events.ClientEvent
import ru.hollowhorizon.hollowengine.common.events.factory.EventHandler

/** Sent after auxiliary cameras finish. A consumer always takes precedence over a replacement. */
class PlayerViewEvent(val visible: Boolean = true) : ClientEvent {
    private var replaced = false
    private var required = false

    internal val shouldRender get() = required || (visible && !replaced)

    /** The presenter has a current image and supplies an opaque background for the entire viewport. */
    fun replacePlayerView() {
        replaced = true
    }

    /** Request the pass even for a hidden viewport, for example to capture a world screenshot. */
    fun requirePlayerView() {
        required = true
    }

    companion object : EventHandler<PlayerViewEvent>()
}
