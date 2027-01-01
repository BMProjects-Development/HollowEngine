package ru.hollowhorizon.hollowengine.common.utils

import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.*
import net.minecraft.server.packs.resources.ResourceManager
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.data.LayeredPackResources

fun ResourceManager.walk(path: String, suffix: String = ""): Set<ResourceLocation> =
    this.listResources(path) { location ->
        // Если суффикс пуст, принимаем все.
        // Иначе проверяем, оканчивается ли путь ресурса на суффикс.
        suffix.isEmpty() || location.path.endsWith(suffix)
    }.keys

data class PackResourceEntry(
    val location: ResourceLocation,
    val sourcePackId: String,
    val lowerPackIds: List<String> = emptyList(),
)

/** Low priority first, including overlays and the separate project and addon layers. */
internal fun ResourceManager.resourceLayers(): List<PackResources> =
    listPacks().use { packs -> packs.toList().flatMap { it.layersInOrder() } }

private fun PackResources.layersInOrder(): List<PackResources> = when (this) {
    is LayeredPackResources -> layers.asReversed().flatMap { it.layersInOrder() }
    is CompositePackResources -> packResourcesStack.asReversed().flatMap { it.layersInOrder() }
    else -> listOf(this)
}

fun ResourceManager.listPackResources(type: PackType, namespace: String? = null): List<PackResourceEntry> {
    val resources = linkedMapOf<ResourceLocation, PackResourceEntry>()
    for (pack in resourceLayers()) {
        val namespaces = pack.getNamespaces(type)
        for (name in namespaces) {
            if (namespace != null && namespace != name) continue
            for (location in pack.listResourceLocations(type, name)) {
                val previous = resources[location]
                resources[location] = PackResourceEntry(
                    location, pack.packId(), previous?.let { it.lowerPackIds + it.sourcePackId }.orEmpty(),
                )
            }
        }
    }
    return resources.values.toList()
}

/** The vanilla listResources API requires a nonempty directory and cannot enumerate namespace roots. */
internal fun PackResources.listResourceLocations(type: PackType, namespace: String): Set<ResourceLocation> {
    val locations = linkedSetOf<ResourceLocation>()
    val collect = PackResources.ResourceOutput { location, _ -> locations += location }
    try {
        when (this) {
            is VanillaPackResources -> pathsForType[type].orEmpty().forEach { path ->
                PathPackResources.listPath(namespace, path.resolve(namespace), emptyList(), collect)
            }
            is PathPackResources -> PathPackResources.listPath(
                namespace, root.resolve(type.directory).resolve(namespace), emptyList(), collect,
            )
            is FilePackResources -> {
                val base = listOf(prefix, type.directory, namespace).filter(String::isNotEmpty).joinToString("/") + "/"
                zipFileAccess.getOrCreateZipFile()?.entries()?.asSequence()?.forEach { entry ->
                    if (!entry.isDirectory && entry.name.startsWith(base)) {
                        val path = entry.name.removePrefix(base)
                        if (path.split('/').none { it.isEmpty() || it == "." || it == ".." }) {
                            ResourceLocation.tryBuild(namespace, path)?.let(locations::add)
                        }
                    }
                }
            }
            else -> listResources(type, namespace, "", collect)
        }
    } catch (failure: Exception) {
        HollowEngine.LOGGER.warn("Could not list {} in pack {}", namespace, packId(), failure)
    }
    return locations
}
