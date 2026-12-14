package ru.hollowhorizon.hollowengine.common.ui.hud

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.common.events.ClientEvent
import ru.hollowhorizon.hollowengine.common.events.factory.EventHandler
import ru.hollowhorizon.hollowengine.common.events.factory.post
import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks which HUD layers are suppressed. Both vanilla layers (hidden during a cutscene, say) and
 * scripted ones go through here, so a caller never has to know whether the layer it wants gone is
 * ours or Minecraft's.
 *
 * Hiding is keyed by an owner so independent systems can suppress the same layer without fighting:
 * a layer stays hidden until every owner has released it.
 */
object HudLayerRegistry {
    private val hidden = ConcurrentHashMap<ResourceLocation, Set<String>>()
    internal class VisibilityChanged(val layer: ResourceLocation) : ClientEvent
    internal val onVisibilityChanged = EventHandler<VisibilityChanged>()

    fun hide(layer: ResourceLocation, owner: String = DefaultOwner) {
        var changed = false
        hidden.compute(layer) { _, owners ->
            changed = owners == null
            owners.orEmpty() + owner
        }
        if (changed) onVisibilityChanged.post { VisibilityChanged(layer) }
    }

    fun show(layer: ResourceLocation, owner: String = DefaultOwner) {
        var changed = false
        hidden.computeIfPresent(layer) { _, owners ->
            val remaining = owners - owner
            changed = remaining.isEmpty()
            remaining.ifEmpty { null }
        }
        if (changed) onVisibilityChanged.post { VisibilityChanged(layer) }
    }

    fun isHidden(layer: ResourceLocation): Boolean = hidden.containsKey(layer)

    val hiddenLayers: Set<ResourceLocation> get() = hidden.keys.toSet()

    /** Replaces everything [owner] hides with [layers]; used to apply a server's hide list wholesale. */
    fun setHidden(layers: Collection<ResourceLocation>, owner: String) {
        hidden.keys.toList().forEach { layer -> if (layer !in layers) show(layer, owner) }
        layers.forEach { layer -> hide(layer, owner) }
    }

    fun releaseAll(owner: String) {
        hidden.keys.toList().forEach { layer -> show(layer, owner) }
    }

    fun clear() {
        for (layer in hidden.keys.toList()) {
            if (hidden.remove(layer) != null) onVisibilityChanged.post { VisibilityChanged(layer) }
        }
    }

    const val DefaultOwner = "hollowengine"

    /** Owner used for hide requests that arrived from the server. */
    const val ServerOwner = "server"
}
