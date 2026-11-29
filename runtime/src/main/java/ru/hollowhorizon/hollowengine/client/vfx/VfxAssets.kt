package ru.hollowhorizon.hollowengine.client.vfx

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.decals.DecalTextures
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxShaders
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefabs
import ru.hollowhorizon.hollowengine.common.vfx.VfxFormat

/**
 * The `.vfx` files of every loaded pack, by resource id.
 */
object VfxAssets {
    internal var revision: Int = 0
        private set

    init {
        ScenePrefabs.onEffectReloaded { side, id ->
            if (side == LogicalSide.CLIENT) onEffectReloaded(id)
        }
    }

    val ids: Set<ResourceLocation> get() = ScenePrefabs.clientEffects()

    internal fun prefab(id: ResourceLocation): ScenePrefab? {
        if (!id.path.endsWith(VfxFormat.EXTENSION)) return null
        return ScenePrefabs.get(id, LogicalSide.CLIENT)
    }

    /** Accepts full resource paths as well as names relative to the effect folder. */
    internal fun resolveId(id: String): ResourceLocation? {
        val resource = ResourceLocation.tryParse(id.trim()) ?: return null
        val path = resource.path
        val prefix = "${VfxFormat.RESOURCE_FOLDER}/"
        if (!path.startsWith(prefix) && '/' in path && prefab(resource) != null) return resource
        val qualified = if (path.startsWith(prefix)) path else prefix + path
        val filename = if (qualified.endsWith(VfxFormat.EXTENSION)) qualified else qualified + VfxFormat.EXTENSION
        return resource.withPath(filename)
    }

    internal fun instantiate(id: String, environment: VfxEnvironment): VfxEffect? =
        resolveId(id)?.let(::prefab)?.let { loaded ->
            VfxEffect.fromPrefab(loaded, id, environment)
        }

    internal fun onEffectReloaded(id: ResourceLocation) {
        revision++
        VfxScenes.onEffectReloaded(id)
    }

    internal fun onAssetsReloaded() {
        revision++
        VfxScenes.onAssetsReloaded()
        VfxShaders.clear()
        DecalTextures.clearAspects()
        VfxModelSurfaces.clear()
    }
}
