package ru.hollowhorizon.hollowengine.common.animation

import ru.hollowhorizon.hollowengine.api.schema.SchemaCopyable

/** A component whose presentation needs the local time of the clip driving it. */
interface ClipTimed

/** Each attachment owns its clock. The last player to sample the component supplies its time. */
class ClipClock internal constructor() : SchemaCopyable {
    private val samples = linkedMapOf<Any, Float>()

    @Volatile
    var seconds: Float? = null
        private set

    internal fun sample(player: Any, time: Float) {
        samples.remove(player)
        samples[player] = time
        seconds = time
    }

    internal fun release(player: Any) {
        samples.remove(player)
        seconds = samples.values.lastOrNull()
    }

    override fun copyForSchema() = this
}
