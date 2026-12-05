package ru.hollowhorizon.hollowengine.common.colliders

import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.resources.ResourceManager
import net.minecraft.server.packs.resources.ResourceManagerReloadListener
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.api.ReloadListener
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefabs
import java.io.InputStream

/**
 * Server-side animator metadata read alongside a model; collider geometry lives on `SceneObject` components.
 */
@ReloadListener
object ServerColliderAssets : ResourceManagerReloadListener {
    class Assets(readAnimator: () -> Animator?) {
        val animator: Animator? by lazy(readAnimator)

        /** Whether the animator has states the server runs, so the model is posed here with or without colliders. */
        val runsOnServer: Boolean by lazy { animator?.runsOnServer() == true }
    }

    private val cache = HashMap<String, Assets>()
    private val animators = HashMap<ResourceLocation, Animator?>()

    fun of(model: String): Assets = cache.getOrPut(model) { load(model) }

    fun animatorOf(model: String): Animator? = of(model).animator

    fun animatorById(location: ResourceLocation): Animator? {
        if (location.toString() == StandardPlayerAnimatorPreset.ID) {
            return StandardPlayerAnimatorPreset.create()
        }
        return animators.getOrPut(location) { readAnimatorBytes(location) }
    }

    fun runsOnServer(model: String): Boolean = of(model).runsOnServer

    /** Forgets [model] so an edited model/animator or legacy `.rig` is imported again on the server. */
    fun invalidate(model: String) {
        cache.remove(model)
        ResourceLocation.tryParse(model)?.let { location ->
            ModelPrefabImporter.invalidate(location, LogicalSide.SERVER)
            Scene.reloadDependentSources(LogicalSide.SERVER, location)
        }
    }

    /** Forgets a cached `.animator` asset (for example after saving it in the IDE). */
    fun invalidateAnimator(id: String) {
        ResourceLocation.tryParse(id)?.let(animators::remove)
        cache.clear()
    }

    override fun onResourceManagerReload(resourceManager: ResourceManager) {
        cache.clear()
        animators.clear()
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
        val metadata = read(CompanionMeta.indexLocation(location)) {
            ModelMetadata.parse(it.readBytes().decodeToString(), model)
        } ?: read(CompanionMeta.legacyMetadataLocation(location)) {
            ModelMetadata.parse(it.readBytes().decodeToString(), model)
        }
        val controller = metadata?.animationController ?: return null
        return animatorById(controller)
    }

    private fun readAnimatorBytes(location: ResourceLocation): Animator? {
        read(location) { AnimatorNbt.read(it.readBytes()) }?.let { return it }
        val bytes = ScenePrefabs.readCompanion(location) ?: return null
        return runCatching { AnimatorNbt.read(bytes) }
            .onFailure { HollowEngine.LOGGER.warn("Could not read '{}' for colliders: {}", location, it.message) }
            .getOrNull()
    }

    private fun <T> read(location: ResourceLocation, decode: (InputStream) -> T): T? {
        if (!ModelResourceIO.exists(location)) return null
        return runCatching {
            ModelResourceIO.open(location).use(decode)
        }.onFailure { HollowEngine.LOGGER.warn("Could not read '{}' for colliders: {}", location, it.message) }
            .getOrNull()
    }
}
