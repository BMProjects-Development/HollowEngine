package ru.hollowhorizon.hollowengine.addons.narrative.waits

import kotlinx.coroutines.CompletableDeferred
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.addons.narrative.story.*
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.extensionOrNull
import ru.hollowhorizon.hollowengine.common.ui.scene.UiWidget
import ru.hollowhorizon.hollowengine.common.ui.scene.listenForClick

data class WidgetClick(val player: ServerPlayer, val widget: SceneAddress) : StoryRecord

/** Use a distinct name for each choice in a loop. A repeated segment reuses the recorded choice. */
suspend fun awaitClick(vararg targets: UiWidget, name: String = "click", by: ServerPlayer? = null): WidgetClick {
    require(targets.isNotEmpty() && name.isNotBlank())
    val run = currentRun("awaitClick()")
    val owner = run.context.owner
    val player = owner.entity as? ServerPlayer
    require(player == null || by == null || player.uuid == by.uuid)
    val expected = (player ?: by)?.uuid
    return remember("ui/$name") {
        val result = CompletableDeferred<WidgetClick>()
        val subscriptions = mutableListOf<AutoCloseable>()
        try {
            for (widget in targets.distinct()) {
                require(widget.scene.context.side == LogicalSide.SERVER)
                val entity = requireNotNull(widget.scene.extensionOrNull<Entity>()) { "A server widget needs an entity host" }
                require(entity.server === owner.server)
                subscriptions += widget.listenForClick { sender ->
                    if (sender is ServerPlayer && (expected == null || sender.uuid == expected)) {
                        val address = widget.sceneObject?.address ?: return@listenForClick
                        result.complete(WidgetClick(sender, address.withOwner(entity.uuid)))
                    }
                }
            }
            result.await()
        } finally {
            subscriptions.forEach(AutoCloseable::close)
        }
    }
}
