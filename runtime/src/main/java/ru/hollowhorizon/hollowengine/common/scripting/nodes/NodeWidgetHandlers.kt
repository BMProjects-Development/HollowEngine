package ru.hollowhorizon.hollowengine.common.scripting.nodes

import kotlinx.coroutines.launch
import net.minecraft.world.entity.player.Player
import ru.hollowhorizon.hollowengine.common.scene.componentOfType
import ru.hollowhorizon.hollowengine.common.scene.extension
import ru.hollowhorizon.hollowengine.common.ui.scene.SceneWidgetInput
import ru.hollowhorizon.hollowengine.common.ui.scene.UiWidget
import ru.hollowhorizon.hollowengine.common.ui.scene.listenForClick

/** Resolve the target after attachment. Use onClick(::button) for a componentRef. */
context(script: NodeScript)
fun onClick(
    target: () -> UiWidget? = { script.sceneObject?.componentOfType<UiWidget>(true) },
    handler: suspend (Player) -> Unit,
) {
    script.subscribeWhileActive {
        target()?.listenForClick { player -> script.launch { handler(player) } }
    }
}

context(script: NodeScript)
fun onHover(
    target: () -> UiWidget? = { script.sceneObject?.componentOfType<UiWidget>(true) },
    handler: suspend (Boolean) -> Unit,
) {
    script.client {
        script.subscribeWhileActive {
            val widget = target()
            widget?.sceneObject?.let { node ->
                node.scene.extension(::SceneWidgetInput).listen(node, hover = { inside -> script.launch { handler(inside) } })
            }
        }
    }
}
