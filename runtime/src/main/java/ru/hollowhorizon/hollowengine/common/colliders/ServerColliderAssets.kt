package ru.hollowhorizon.hollowengine.common.colliders

import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.resources.ResourceManager
import net.minecraft.server.packs.resources.ResourceManagerReloadListener
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.api.ReloadListener
import ru.hollowhorizon.hollowengine.client.models.internal.manager.AnimatorAssets
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.files.EngineAssets
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.Scene

/**
 * Server-side model metadata and animator lookup; collider geometry lives on `SceneObject` components.
 */
@ReloadListener
object ServerColliderAssets : ResourceManagerReloadListener {
    class Assets(readAnimator: () -> Animator?) {
        val animator: Animator? by lazy(readAnimator)

        /** Whether the animator has states the server runs, so the model is posed here with or without colliders. */
        val runsOnServer: Boolean by lazy { animator?.runsOnServer() == true }
    }

    private val cache = HashMap<String, Assets>()

    fun of(model: String): Assets = cache.getOrPut(model) { load(model) }

    fun animatorOf(model: String): Animator? = of(model).animator

    fun runsOnServer(model: String): Boolean = of(model).runsOnServer

    /** Forgets [model] so an edited model/animator is imported again on the server. */
    fun invalidate(model: String) {
        cache.remove(model)
        ResourceLocation.tryParse(model)?.let { location ->
            ModelPrefabImporter.invalidate(location, LogicalSide.SERVER)
            Scene.reloadDependentSources(LogicalSide.SERVER, location)
        }
    }

    fun clearCache() {
        cache.clear()
    }

    override fun onResourceManagerReload(resourceManager: ResourceManager) {
        cache.clear()
        ServerModelAnimationMetadata.clearCache()
        ModelPrefabImporter.invalidate(LogicalSide.SERVER)
        Scene.reloadAll(LogicalSide.SERVER)
        ServerModelArmature.syncAll()
    }

    private fun load(model: String): Assets {
        val location = ResourceLocation.tryParse(model)?.takeIf { model.isNotBlank() } ?: return Assets { null }
        return Assets { animatorOf(location, model) }
    }

    private fun animatorOf(location: ResourceLocation, model: String): Animator? {
        val metadata = readMetadata(CompanionMeta.indexLocation(location), model)
            ?: readMetadata(CompanionMeta.legacyMetadataLocation(location), model)
        val controller = metadata?.animationController ?: return null
        return AnimatorAssets.get(controller, LogicalSide.SERVER)
    }

    private fun readMetadata(location: ResourceLocation, model: String): ModelMetadata? {
        val stream = EngineAssets.open(location, LogicalSide.SERVER) ?: return null
        return runCatching {
            stream.use { ModelMetadata.parse(it.readBytes().decodeToString(), model) }
        }.onFailure { HollowEngine.LOGGER.warn("Could not read '{}' for colliders: {}", location, it.message) }
            .getOrNull()
    }
}
