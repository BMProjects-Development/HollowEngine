package ru.hollowhorizon.hollowengine.client.ui.scene

import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.hud.HudLayerRegistry
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import java.util.UUID

/** An authored viewport shared by playback and interactive previews. Only explicit projections opt into input. */
class SceneScreen(
    val root: SceneObject,
    private val gameHud: Boolean,
    private val send: (SceneUiRequest) -> Unit = {},
) : AutoCloseable {
    private val id = "screen/${UUID.randomUUID()}"
    private val routes = mutableMapOf<String, ScreenProjection>()
    val host = SceneUiHost { event ->
        val projection = routes[event.presentation] ?: return@SceneUiHost
        if (!projection.isActive || !projection.interactive) return@SceneUiHost
        if (event.serverBinding == null) SceneUiEvent.post(event)
        else event.request(projection)?.let(send)
    }
    var interactive = false
        private set
    var freeCursor = false
        private set
    private val mounts = mutableMapOf<String, SceneUiPresentation>()
    private var dirty = true
    private var closed = false
    private val subscription = root.scene.onChanged.register { event ->
        when (event) {
            is SceneChangedEvent.Hierarchy, is SceneChangedEvent.Activity -> dirty = true
            is SceneChangedEvent.Component -> {
                if (event.change !is ComponentChange.Properties || event.owner.component(event.id) is ScreenProjection)
                    dirty = true
            }
            else -> Unit
        }
    }

    init {
        try {
            publish()
        } catch (failure: Exception) {
            close()
            throw failure
        }
    }

    fun publish() {
        if (!dirty || closed) return
        dirty = false
        interactive = false
        freeCursor = false
        routes.clear()
        val remaining = mounts.keys.toMutableSet()
        val surfaces = mutableListOf<UiSurface>()
        val projections = mutableListOf<ScreenProjection>()
        fun visit(node: SceneObject) {
            projections.addAll(node.componentsOfType<ScreenProjection>())
            val surface = node.componentOfType<UiSurface>(includeDisabled = true)
            if (surface != null) surfaces.add(surface) else node.children.forEach(::visit)
        }
        visit(root)
        val hidden = buildSet {
            var order = 0
            fun mount(surface: UiSurface, projection: ScreenProjection?): Boolean {
                val node = surface.sceneObject ?: return false
                if (!node.isActive || !node.isVisible || !node.componentEnabled(surface.componentId)) return false
                val key = "$id/${(order++).toString().padStart(10, '0')}"
                remaining.remove(key)
                val accepts = projection?.interactive == true
                if (projection != null) {
                    if (projection.cursor.requestsPointer(accepts)) freeCursor = true
                    if (accepts) {
                        interactive = true
                        routes[key] = projection
                    }
                }
                mounts[key] = host.show(key, surface, projection?.layer ?: 0, interactive = accepts)
                return true
            }
            for (projection in projections) {
                val node = projection.sceneObject ?: continue
                val source = projection.resolveSurface() ?: continue
                surfaces.remove(source)
                if (!node.isActive || !node.isVisible || !node.componentEnabled(projection.componentId)) continue
                if (node.hasEnabledComponent<UiMarker>() || source.scene !== root.scene) continue
                if (mount(source, projection)) addAll(projection.hiddenLayers)
            }
            for (surface in surfaces) mount(surface, null)
        }
        for (key in remaining) mounts.remove(key)?.close()
        if (gameHud) HudLayerRegistry.setHidden(hidden, id)
    }

    override fun close() {
        if (closed) return
        closed = true
        subscription.close()
        if (gameHud) HudLayerRegistry.releaseAll(id)
        routes.clear()
        mounts.clear()
        host.close()
    }
}
