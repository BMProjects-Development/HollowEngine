package ru.hollowhorizon.hollowengine.client.vfx

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.decals.DecalTextures
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxShaders
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefabs
import ru.hollowhorizon.hollowengine.common.scene.extension
import ru.hollowhorizon.hollowengine.common.vfx.VfxFormat

/**
 * The `.vfx` and `.prefab` effect assets of every loaded pack, by resource id.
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

    internal fun prefab(id: ResourceLocation): ScenePrefab? = ScenePrefabs.get(id, LogicalSide.CLIENT)

    /** Accepts full resource locations (`ns:vfx/soul.vfx`, `ns:prefabs/hit.prefab`) and short effect paths (`ns:soul`). */
    internal fun resolveId(id: String): ResourceLocation? {
        val trimmed = id.trim()
        if (trimmed.isEmpty()) return null
        val direct = ScenePrefabs.parse(trimmed)
        if (direct != null && prefab(direct) != null) return direct
        val resource = ResourceLocation.tryParse(trimmed) ?: return null
        val path = resource.path
        val prefix = "${VfxFormat.RESOURCE_FOLDER}/"
        if (!path.startsWith(prefix) && '/' in path && prefab(resource) != null) return resource
        val qualified = if (path.startsWith(prefix)) path else prefix + path
        val filename = if (qualified.endsWith(VfxFormat.EXTENSION)) qualified else qualified + VfxFormat.EXTENSION
        return resource.withPath(filename)
    }

    internal fun instantiateScene(id: String, environment: VfxEnvironment): Pair<Scene, SceneObject>? {
        val loaded = resolveId(id)?.let(::prefab) ?: return null
        val scene = Scene(ClientSceneContext())
        return try {
            val root = scene.create("effect")
            loaded.applyTo(root, syncOnly = false, preserveIds = true)
            val runtime = scene.extension(::SceneVfxEffects)
            runtime.asset = id
            runtime.environment = environment
            scene to root
        } catch (failure: Throwable) {
            scene.close()
            throw failure
        }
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
