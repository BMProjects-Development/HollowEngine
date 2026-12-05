package ru.hollowhorizon.hollowengine.client.models.internal.manager

import net.minecraft.client.Minecraft
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.resources.ResourceManager
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.models.Animator
import ru.hollowhorizon.hollowengine.common.models.AnimatorNbt
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefabs
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap

/**
 * The animators models can wear, by id.
 */
object AnimatorAssets {
    private val assets = ConcurrentHashMap<ResourceLocation, Animator>()

    fun register(id: ResourceLocation, animator: Animator) {
        assets[id] = animator
    }

    fun unregister(id: ResourceLocation) {
        assets.remove(id)
    }

    fun get(id: ResourceLocation?): Animator? {
        if (id == null) return null
        assets[id]?.let { return it }
        val loaded = loadOnDemand(id) ?: return null
        assets[id] = loaded
        return loaded
    }

    fun ids(): List<String> = assets.keys.map { it.toString() }.sorted()

    /**
     * Re-reads every `.animator` in the pack; code-registered animators are left alone.
     */
    fun reload(manager: ResourceManager) {
        ROOTS.forEach { root ->
            manager.listResources(root) { it.path.endsWith(SUFFIX) }.forEach { (location, resource) ->
                try {
                    val bytes = resource.open().use { it.readAllBytes() }
                    assets[location] = AnimatorNbt.read(bytes)
                } catch (e: Exception) {
                    HollowEngine.LOGGER.warn("Could not read animator '{}': {}", location, e.message)
                }
            }
        }
    }

    private fun loadOnDemand(id: ResourceLocation): Animator? {
        val bytes = readCandidateBytes(id) ?: return null
        return runCatching { AnimatorNbt.read(bytes) }
            .onFailure { HollowEngine.LOGGER.warn("Could not read animator '{}': {}", id, it.message) }
            .getOrNull()
    }

    private fun readCandidateBytes(id: ResourceLocation): ByteArray? {
        ScenePrefabs.readCompanion(id)?.let { return it }
        if (id.path.endsWith(SUFFIX)) {
            val localFile = DirectoryManager.HOLLOW_ENGINE.resolve("assets/${id.namespace}/${id.path}")
            if (Files.isRegularFile(localFile)) {
                return runCatching { Files.readAllBytes(localFile) }.getOrNull()
            }
        }
        return runCatching {
            Minecraft.getInstance()?.resourceManager?.getResource(id)?.orElse(null)?.open()?.use { it.readAllBytes() }
        }.getOrNull()
    }

    const val SUFFIX = ".animator"
    val ROOTS = listOf("models", "animations", "vfx", "prefabs")
}
