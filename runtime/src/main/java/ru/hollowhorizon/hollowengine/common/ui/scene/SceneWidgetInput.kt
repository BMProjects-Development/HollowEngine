package ru.hollowhorizon.hollowengine.common.ui.scene

import net.minecraft.world.entity.player.Player
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.*
import java.util.UUID

/** Listeners belong to the widget, even when several projections show the same surface. */
internal class SceneWidgetInput {
    private class Listeners {
        val clicks = linkedMapOf<UUID, (Player) -> Unit>()
        val hover = linkedMapOf<UUID, (Boolean) -> Unit>()
        var token: UUID? = null
        var remote: UUID? = null
        lateinit var removal: AutoCloseable
    }

    private val targets = mutableMapOf<SceneObject, Listeners>()

    private fun listeners(node: SceneObject): Listeners = targets.getOrPut(node) {
        Listeners().apply { removal = node.onRemoval { targets.remove(node) } }
    }

    private fun changed(node: SceneObject, target: Listeners) {
        if (targets[node] !== target) return
        if (target.clicks.isEmpty() && target.hover.isEmpty() && target.remote == null) {
            targets.remove(node)
            target.removal.close()
        }
        node.componentOfType<UiWidget>(true)?.let { node.componentSet.runtimeChanged(it.componentId) }
    }

    fun listen(node: SceneObject, click: ((Player) -> Unit)? = null, hover: ((Boolean) -> Unit)? = null): AutoCloseable {
        require(node.componentOfType<UiWidget>(true) != null)
        val target = listeners(node)
        val id = UUID.randomUUID()
        fun publish() {
            if (click != null && node.scene.context.side == LogicalSide.SERVER)
                target.token = if (target.clicks.isEmpty()) null else UUID.randomUUID()
            changed(node, target)
        }
        if (click != null) target.clicks[id] = click
        if (hover != null) target.hover[id] = hover
        publish()
        return AutoCloseable {
            if (target.clicks.remove(id) != null || target.hover.remove(id) != null) publish()
        }
    }

    fun receive(node: SceneObject, token: UUID?) {
        if (targets[node]?.remote == token) return
        val target = listeners(node)
        target.remote = token
        changed(node, target)
    }

    fun subscriptions(): List<WidgetSubscription> = targets.mapNotNull { (node, listeners) ->
        listeners.token?.let { WidgetSubscription(node.address, it) }
    }

    fun replaceRemote(scene: Scene, subscriptions: List<WidgetSubscription>) {
        val next = subscriptions.associate { it.widget to it.token }
        for (node in targets.keys.toList()) if (node.address !in next) receive(node, null)
        for ((address, token) in next) scene.resolve(address)?.let { receive(it, token) }
    }

    fun token(node: SceneObject) = targets[node]?.token
    fun remote(node: SceneObject) = targets[node]?.remote
    fun clickable(node: SceneObject) = targets[node]?.let { it.remote != null || it.clicks.isNotEmpty() } == true
    fun hoverable(node: SceneObject) = targets[node]?.hover?.isNotEmpty() == true

    fun click(node: SceneObject, player: Player) {
        val target = targets[node] ?: return
        for (id in target.clicks.keys.toList()) target.clicks[id]?.invoke(player)
    }

    fun hover(node: SceneObject, inside: Boolean) {
        val target = targets[node] ?: return
        for (id in target.hover.keys.toList()) target.hover[id]?.invoke(inside)
    }
}

fun UiWidget.listenForClick(handler: (Player) -> Unit): AutoCloseable =
    scene.extension(::SceneWidgetInput).listen(checkNotNull(sceneObject), click = handler)

internal fun widgetClickAction(token: UUID) = "hollowengine:click/$token"
