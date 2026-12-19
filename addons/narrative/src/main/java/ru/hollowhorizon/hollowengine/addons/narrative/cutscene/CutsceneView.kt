package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import ru.hollowhorizon.hollowengine.client.ui.HollowUiFrame
import ru.hollowhorizon.hollowengine.client.ui.UiColor
import ru.hollowhorizon.hollowengine.client.ui.scene.SceneUiHost
import ru.hollowhorizon.hollowengine.client.ui.scene.SceneUiPresentation
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.hud.HudLayerRegistry
import ru.hollowhorizon.hollowengine.common.ui.scene.ScreenProjection
import ru.hollowhorizon.hollowengine.common.ui.scene.UiMarker
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSurface
import java.util.UUID

/** Top-level surfaces use the viewport. Nested surfaces remain inputs of their own widgets. */
class CutsceneView internal constructor(
    private val run: CutsceneRun,
    private val gameHud: Boolean,
    private val detached: (CutsceneView) -> Unit,
) : AutoCloseable {
    private val root = run.root
    private val id = "cutscene/${UUID.randomUUID()}"
    private val host = SceneUiHost().apply { if (!run.asset.playerBackground) backdrop = UiColor.Black }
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

    internal fun publish() {
        if (!dirty || closed) return
        dirty = false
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
            fun mount(surface: UiSurface, layer: Int): Boolean {
                val node = surface.sceneObject ?: return false
                if (!node.isActive || !node.isVisible || !node.componentEnabled(surface.componentId)) return false
                val key = "$id/${(order++).toString().padStart(10, '0')}"
                remaining.remove(key)
                mounts[key] = host.show(key, surface, layer, interactive = false)
                return true
            }
            for (projection in projections) {
                val node = projection.sceneObject ?: continue
                val source = projection.resolveSurface() ?: continue
                surfaces.remove(source)
                if (!node.isActive || !node.isVisible || !node.componentEnabled(projection.componentId)) continue
                if (node.hasEnabledComponent<UiMarker>()) continue
                if (mount(source, projection.layer)) addAll(projection.hiddenLayers)
            }
            for (surface in surfaces) mount(surface, 0)
        }
        for (key in remaining) mounts.remove(key)?.close()
        if (gameHud) HudLayerRegistry.setHidden(hidden, id)
    }

    fun frame(width: Float, height: Float, nowNanos: Long): HollowUiFrame {
        check(!closed)
        publish()
        return host.frame(width, height, -1f, -1f, nowNanos).copy(materialTime = run.seconds)
    }

    override fun close() {
        if (closed) return
        closed = true
        detached(this)
        subscription.close()
        if (gameHud) HudLayerRegistry.releaseAll(id)
        mounts.clear()
        host.close()
    }
}
