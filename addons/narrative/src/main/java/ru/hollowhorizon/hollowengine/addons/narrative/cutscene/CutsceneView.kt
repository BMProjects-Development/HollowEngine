package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import net.minecraft.client.Minecraft
import ru.hollowhorizon.hollowengine.client.ui.HollowUiFrame
import ru.hollowhorizon.hollowengine.client.ui.UiColor
import ru.hollowhorizon.hollowengine.client.ui.UiHudInput
import ru.hollowhorizon.hollowengine.client.ui.scene.SceneScreen
import ru.hollowhorizon.hollowengine.common.ui.scene.SceneUiRequest

class CutsceneView internal constructor(
    private val run: CutsceneRun,
    private val gameHud: Boolean,
    private val detached: (CutsceneView) -> Unit,
    send: (SceneUiRequest) -> Unit,
) : AutoCloseable {
    private val screen = SceneScreen(run.root, gameHud, send)
    private val host = screen.host.apply { if (!run.asset.playerBackground) backdrop = UiColor.Black }
    private val input = UiHudInput(host.runtime) { gameHud && screen.interactive && Minecraft.getInstance().screen == null }

    internal fun publish() = screen.publish()

    internal fun presented() = input.present(screen.interactive, screen.freeCursor)

    fun frame(width: Float, height: Float, nowNanos: Long): HollowUiFrame {
        publish()
        val (x, y) = if (gameHud && screen.interactive && Minecraft.getInstance().screen == null)
            input.currentPointer(width, height) else -1f to -1f
        return host.frame(width, height, x, y, nowNanos).copy(materialTime = run.seconds)
    }

    override fun close() {
        detached(this)
        input.detach()
        screen.close()
    }
}
