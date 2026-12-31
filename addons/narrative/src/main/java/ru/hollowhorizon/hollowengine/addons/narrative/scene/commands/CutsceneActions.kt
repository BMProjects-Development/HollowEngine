package ru.hollowhorizon.hollowengine.addons.narrative.scene.commands

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.CutsceneHandle
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.CutsceneResult
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.CutsceneStreams
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.playCutscene
import ru.hollowhorizon.hollowengine.addons.narrative.speech.audience
import ru.hollowhorizon.hollowengine.addons.narrative.story.SimpleAction
import ru.hollowhorizon.hollowengine.addons.narrative.story.StoryCategory
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import java.util.UUID
import kotlin.time.Duration

/** Waits for this run, with an optional time limit that includes preparation. */
@EditorCategory(StoryCategory.CAMERA)
@SimpleAction("cutscene")
suspend fun ServerPlayer.showCutscene(name: String, time: Duration? = null): CutsceneResult =
    serverLevel().present(time) { this@showCutscene.playCutscene(name) }

/** One shared run for the scene audience or the explicit viewers in [to]. */
@EditorCategory(StoryCategory.CAMERA)
@SimpleAction("shared-cutscene")
suspend fun ServerLevel.showCutscene(
    name: String, to: List<ServerPlayer>? = null, time: Duration? = null,
): CutsceneResult {
    val viewers = to ?: audience().orEmpty()
    return present(time) { playCutscene(name, viewers) }
}

private suspend inline fun ServerLevel.present(time: Duration?, start: () -> CutsceneHandle): CutsceneResult {
    currentCoroutineContext().ensureActive()
    if (time != null && !time.isPositive()) return CutsceneResult.CANCELLED
    val owner = server
    return start().awaitPresentation(time) { id ->
        if (owner.isSameThread) CutsceneStreams.releaseInitialAudience(id)
        else withContext(NonCancellable + owner.asCoroutineDispatcher()) { CutsceneStreams.releaseInitialAudience(id) }
    }
}

internal suspend fun CutsceneHandle.awaitPresentation(time: Duration?, release: suspend (UUID) -> Unit): CutsceneResult {
    return try {
        if (time == null) await() else withTimeoutOrNull(time) { await() } ?: CutsceneResult.CANCELLED
    } finally {
        if (result == null) release(id)
    }
}
