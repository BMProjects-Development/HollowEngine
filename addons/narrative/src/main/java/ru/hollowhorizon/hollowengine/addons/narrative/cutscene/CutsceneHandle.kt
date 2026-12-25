package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import ru.hollowhorizon.hollowengine.common.utils.math.Easing
import ru.hollowhorizon.hollowengine.common.utils.math.Easing.Easing as Curve
import kotlinx.coroutines.CompletableDeferred
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import ru.hollowhorizon.hollowengine.common.playback.TimelineEvent
import ru.hollowhorizon.hollowengine.common.scene.extensionOrNull
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeScript
import java.util.UUID

/** Commands and subscriptions belong to the server thread. Awaiting does not own the run. */
class CutsceneHandle internal constructor(val id: UUID, val path: String, val shared: Boolean) {
    private val completion = CompletableDeferred<CutsceneResult>()
    private val listeners = mutableListOf<(TimelineEvent) -> Unit>()
    var result: CutsceneResult? = null
        private set
    val viewers get() = CutsceneStreams.viewers(id)

    suspend fun await(): CutsceneResult = completion.await()

    fun onMarker(listener: (TimelineEvent) -> Unit) = apply {
        if (result == null) listeners.add(listener)
    }

    fun onEvent(name: String, action: () -> Unit) = onMarker { if (it.name == name) action() }

    internal fun subscribe(name: String, action: () -> Unit): AutoCloseable {
        val listener: (TimelineEvent) -> Unit = { if (it.name == name) action() }
        onMarker(listener)
        return AutoCloseable { listeners.remove(listener) }
    }

    internal fun emit(event: TimelineEvent) {
        for (listener in listeners.toList()) {
            if (result != null) break
            if (listener in listeners) listener(event)
        }
    }

    internal fun complete(reason: CutsceneResult) {
        if (result != null) return
        result = reason
        listeners.clear()
        completion.complete(reason)
    }

    fun addViewer(player: ServerPlayer) = CutsceneStreams.join(id, player)
    fun removeViewer(player: ServerPlayer) = CutsceneStreams.leave(id, player)
    /** Jump immediately. Blend the current pose into the moving destination over [blend] seconds. */
    fun seek(seconds: Float, blend: Float = 0f, easing: Curve = Easing.linear) =
        CutsceneStreams.seek(id, seconds, blend, easing)

    fun jumpTo(marker: String, blend: Float = 0f, easing: Curve = Easing.linear) =
        CutsceneStreams.jump(id, marker, blend, easing)

    fun skip() = CutsceneStreams.end(id, skip = true)
    fun stop() = CutsceneStreams.end(id, skip = false)
}

/** Available in the server branch of a script mounted on the running stage. */
val NodeScript.cutscene: CutsceneHandle
    get() = checkNotNull(scene.extensionOrNull<CutsceneHandle>()) { "No server cutscene owns this script" }

context(script: NodeScript)
fun onCutsceneEvent(name: String, action: () -> Unit) {
    script.server {
        script.subscribeWhileActive { script.cutscene.subscribe(name, action) }
    }
}

val ServerPlayer.currentCutscene: CutsceneHandle? get() = CutsceneStreams.current(this)

/** One shared timeline, including when the audience is empty. */
fun ServerLevel.playCutscene(
    path: String,
    viewers: Collection<ServerPlayer> = emptyList(),
    loop: Boolean = false,
    stopWhenEmpty: Boolean = false,
    anchor: CutsceneAnchor = CutsceneAnchor.WHERE_RECORDED,
): CutsceneHandle = CutsceneStreams.start(this, path, viewers, loop, anchor, shared = true, stopWhenEmpty = stopWhenEmpty)
