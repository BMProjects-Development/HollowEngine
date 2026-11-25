package ru.hollowhorizon.hollowengine.client.vfx

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.decals.DecalTextures
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxShaders
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefabs
import ru.hollowhorizon.hollowengine.common.utils.rl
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

    internal fun resolveId(id: String): ResourceLocation? = ResourceLocation.tryParse(normalize(id))

    internal fun instantiate(id: String, environment: VfxEnvironment): VfxInstance? =
        resolveId(id)?.let(::prefab)?.let { loaded ->
            VfxInstance.fromPrefab(loaded, id, environment)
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

    /** Accepts both `pack:vfx/fire.vfx` and the bare `pack:fire` an author is likely to type. */
    private fun normalize(id: String): String {
        val trimmed = id.trim()
        val resource = trimmed.rl
        val path = resource.path
        val withFolder = if (path.startsWith("${VfxFormat.RESOURCE_FOLDER}/")) path else "${VfxFormat.RESOURCE_FOLDER}/$path"
        val withExtension = if (withFolder.endsWith(VfxFormat.EXTENSION)) withFolder else "$withFolder${VfxFormat.EXTENSION}"
        return "${resource.namespace}:$withExtension"
    }
}
