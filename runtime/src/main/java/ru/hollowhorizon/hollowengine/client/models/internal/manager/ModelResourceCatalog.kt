package ru.hollowhorizon.hollowengine.client.models.internal.manager

import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.resources.ResourceManager
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.models.ModelMetadata

/** Resources available for selection, independent of load attempts and GPU residency. */
internal class ModelResourceCatalog private constructor(
    val locations: Set<ResourceLocation>,
    private val metadata: Map<ResourceLocation, ModelMetadata>,
) {
    val preloaded: Set<ResourceLocation> = metadata.filterValues(ModelMetadata::preload).keys.toSet()

    fun metadata(location: ResourceLocation?): ModelMetadata = metadata[location] ?: ModelMetadata.EMPTY

    /** Direct loads can precede the first reload or point outside the models directory. */
    fun readUnindexed(location: ResourceLocation): ModelMetadata? =
        if (known(location)) null else ModelMetadata.read(location, LogicalSide.CLIENT)

    fun withLoadedMetadata(location: ResourceLocation, value: ModelMetadata?): ModelResourceCatalog =
        if (value == null || value == ModelMetadata.EMPTY || known(location)) this else withMetadata(location, value)

    private fun known(location: ResourceLocation) = location in locations || location in metadata

    fun withMetadata(location: ResourceLocation, value: ModelMetadata): ModelResourceCatalog =
        ModelResourceCatalog(locations, metadata + (location to value))

    companion object {
        val EMPTY = ModelResourceCatalog(emptySet(), emptyMap())

        fun read(manager: ResourceManager, formats: Set<String>): ModelResourceCatalog {
            fun isModel(location: ResourceLocation) =
                formats.any { location.path.endsWith(".$it", ignoreCase = true) }

            val files = manager.listResources("models") {
                isModel(it) || CompanionMeta.isCompanionIndexPath(it.path) || CompanionMeta.isCompanionFolderName(it.path)
            }
            val locations = files.keys.filterTo(linkedSetOf(), ::isModel)
            val metadata = buildMap {
                for (location in locations) {
                    val value = ModelMetadata.read(location) { file ->
                        files[file]?.open()?.use { it.readBytes() }
                    }
                    if (value != ModelMetadata.EMPTY) put(location, value)
                }
            }
            return ModelResourceCatalog(locations, metadata)
        }
    }
}
