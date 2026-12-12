package ru.hollowhorizon.hollowengine.common.scene

/** Only allocated while a player publishes a value. Removing a player reveals the last remaining output. */
internal class EvaluatedComponent<T : Any>(val input: T? = null) {
    private val outputs = linkedMapOf<Any, T>()
    val empty get() = outputs.isEmpty()
    val output get() = outputs.values.lastOrNull()

    fun update(player: Any, value: T?) {
        outputs.remove(player)
        if (value != null) outputs[player] = value
    }
}
