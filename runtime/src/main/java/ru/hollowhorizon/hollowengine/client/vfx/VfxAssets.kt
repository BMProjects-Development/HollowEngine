package ru.hollowhorizon.hollowengine.client.vfx

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.decals.DecalTextures
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxShaders
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefabs
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxEffect
import ru.hollowhorizon.hollowengine.common.vfx.VfxFormat

/**
 * The `.vfx` files of every loaded pack, by resource id.
 */
object VfxAssets {
    private class Asset(val prefab: ScenePrefab) {
        val legacyView by lazy { VfxBranch.inspect(prefab) { VfxBranch.project(it) } }
    }

    private val effects = HashMap<ResourceLocation, Asset>()

    internal var revision: Int = 0
        private set

    init {
        ScenePrefabs.onEffectReloaded { side, id ->
            if (side == LogicalSide.CLIENT) onEffectReloaded(id)
        }
    }

    val ids: Set<ResourceLocation> get() = ScenePrefabs.clientEffects()

    operator fun get(id: ResourceLocation): VfxEffect? = asset(id)?.legacyView

    operator fun get(id: String): VfxEffect? = resolveId(id)?.let(::get)

    internal fun resolveId(id: String): ResourceLocation? = ResourceLocation.tryParse(normalize(id))

    internal fun instantiate(id: String, environment: VfxEnvironment): VfxInstance? =
        resolveId(id)?.let(::asset)?.let { asset ->
            VfxBranch.inspect(asset.prefab) { VfxInstance(it, id, environment) }
        }

    private fun asset(id: ResourceLocation): Asset? {
        if (!id.path.endsWith(VfxFormat.EXTENSION)) return null
        val prefab = ScenePrefabs.get(id, LogicalSide.CLIENT) ?: return null
        return effects[id]?.takeIf { it.prefab === prefab } ?: Asset(prefab).also { effects[id] = it }
    }

    internal fun onEffectReloaded(id: ResourceLocation) {
        effects.clear()
        revision++
        VfxScenes.onEffectReloaded(id)
    }

    internal fun onAssetsReloaded() {
        effects.clear()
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
