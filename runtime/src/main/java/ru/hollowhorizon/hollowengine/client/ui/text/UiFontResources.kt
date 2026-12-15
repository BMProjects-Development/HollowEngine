package ru.hollowhorizon.hollowengine.client.ui.text

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import net.minecraft.server.packs.resources.ResourceManager
import net.minecraft.server.packs.resources.ResourceManagerReloadListener

/**
 * Invalidates font caches and translated UI text when the resource manager reloads.
 */
internal object UiFontResources : ResourceManagerReloadListener {
    var generation by mutableIntStateOf(0)
        private set

    override fun onResourceManagerReload(resourceManager: ResourceManager) {
        generation++
    }
}
