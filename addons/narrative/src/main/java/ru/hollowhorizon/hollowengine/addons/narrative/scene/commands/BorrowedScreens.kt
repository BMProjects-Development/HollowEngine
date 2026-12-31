package ru.hollowhorizon.hollowengine.addons.narrative.scene.commands

/** Screen channels borrowed by one scene, independently for each recipient. */
internal class BorrowedScreens<P, H : Any>(
    private val clearFade: (P) -> Unit,
    private val releaseCamera: (P) -> Unit,
    private val restoreHud: (P, H) -> Unit,
) {
    class State<H : Any> {
        var fade = false
        var camera = false
        private var hudBefore: H? = null

        fun rememberHud(hidden: H) {
            if (hudBefore == null) hudBefore = hidden
        }

        fun takeHud(): H? = hudBefore.also { hudBefore = null }
    }

    private val players = LinkedHashMap<P, State<H>>()

    fun borrow(player: P): State<H> = players.getOrPut(player) { State() }

    fun get(player: P): State<H>? = players[player]

    fun giveBack(player: P) {
        val state = players.remove(player) ?: return
        if (state.fade) clearFade(player)
        if (state.camera) releaseCamera(player)
        state.takeHud()?.let { restoreHud(player, it) }
    }

    fun giveBackAll() {
        players.keys.toList().forEach(::giveBack)
    }
}
