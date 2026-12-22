package ru.hollowhorizon.hollowengine.common.animation

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AuthoredAnimationClip
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.models.ModelArmature
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter
import ru.hollowhorizon.hollowengine.common.models.SharedAssetsReload
import ru.hollowhorizon.hollowengine.common.scene.SceneObject

/** Short names and model#clip share the same model-local overrides on both sides. */
internal object ModelAnimations {
    fun owner(root: SceneObject?): String? {
        if (root == null || root.isRemoved || root.scene.isClosed) return null
        return root.components.values.firstNotNullOfOrNull { (it as? ModelArmature)?.model?.takeIf(String::isNotBlank) }
            ?: root.sceneSource?.location?.takeIf(ModelPrefabImporter::isModelPath)
    }

    private val invalidName = Regex("[^a-z0-9_.-]")

    fun fileStem(name: String) = name.lowercase().replace(invalidName, "_")

    fun companion(model: String, name: String): String? {
        if (name.isBlank() || name.any { it in ":#/\\" } || name == "." || name == "..") return null
        val file = fileStem(name.removeSuffix(AnimationAssets.SUFFIX))
        if (file.isEmpty()) return null
        return "$model#$file${AnimationAssets.SUFFIX}"
    }

    /** An explicit file keeps its path. A named clip checks only its owning model. */
    fun reference(id: String, model: String?): String? = when {
        '#' in id && !id.endsWith(AnimationAssets.SUFFIX) -> companion(id.substringBefore('#'), id.substringAfter('#'))
        model != null -> companion(model, id)
        else -> null
    }

    fun playbackId(id: String, model: String?) = "anim:" + (reference(id, model) ?: CompanionMeta.toHashReference(id))

    fun resolve(
        id: String,
        model: String?,
        client: Boolean,
        embedded: Map<String, AnimationClip>? = null,
        authored: (String, AnimationAsset) -> AnimationClip = ::AuthoredAnimationClip,
    ): AnimationClip? {
        if (id.isBlank()) return null
        val path = reference(id, model)
        if (path != null) AnimationAssets.of(path, client)?.let { return authored(path, it) }
        val qualified = '#' in id && !id.endsWith(AnimationAssets.SUFFIX)
        val owner = if (qualified) id.substringBefore('#') else model
        val name = if (qualified) id.substringAfter('#') else id
        if (owner == model && !embedded.isNullOrEmpty()) {
            embedded[name]?.let { return it }
        } else if (qualified || ':' !in name && '#' !in name) {
            val location = owner?.let(ResourceLocation::tryParse)
            if (location != null) {
                val side = if (client) LogicalSide.CLIENT else LogicalSide.SERVER
                ModelPrefabImporter.resolveModel(location, side)?.animationsByName?.get(name)?.let { return it }
            }
        }
        if (path != null || qualified) return null
        return AnimationAssets.of(id, client)?.let { authored(id, it) }
    }

    fun catalog(model: String, embedded: Map<String, AnimationClip>): List<AnimationClip> =
        names(model, embedded.keys, client = true).mapNotNull { name ->
            resolve(name, model, true, embedded) { _, asset -> AuthoredAnimationClip(name, asset) }
        }

    /** Discovery is for menus and commands only. Sampling never enumerates resources. */
    fun names(model: String, embedded: Set<String>, client: Boolean): Set<String> {
        val owner = ResourceLocation.tryParse(model) ?: return embedded
        val folder = CompanionMeta.companionFolderPath(owner.path)
        val names = LinkedHashSet(embedded)
        val known = embedded.mapTo(hashSetOf(), ::fileStem)
        fun add(file: String) {
            if ('/' in file || !file.endsWith(AnimationAssets.SUFFIX)) return
            val name = file.removeSuffix(AnimationAssets.SUFFIX)
            if (name !in known && companion(model, name) != null) names.add(name)
        }
        fun collect(id: ResourceLocation) {
            if (id.namespace == owner.namespace && id.path.startsWith("$folder/")) add(id.path.substring(folder.length + 1))
        }
        if (client) SharedAssetsReload.clientResources?.listResources(folder) { it.namespace == owner.namespace }
            ?.keys?.forEach(::collect)
        AnimationAssets.loaded(client).forEach(::collect)
        val assets = DirectoryManager.HOLLOW_ENGINE.resolve("assets")
        val dir = assets.resolve(owner.namespace).resolve(folder).normalize()
        if (dir.startsWith(assets)) dir.toFile().listFiles()?.forEach { if (it.isFile) add(it.name) }
        return names
    }
}
