package ru.hollowhorizon.hollowengine.common.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.resources.ResourceLocation
import net.peanuuutz.tomlkt.Toml
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.files.EngineAssets
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForResourceLocation

/**
 * What a model file says about itself, stored in `<model>.hemeta/index.toml`
 * (with fallback to legacy single-file `<model>.hemeta`).
 *
 * ```toml
 * preload = true
 * frustum-culling = false
 * animation-controller = "hollowengine:standard_player"
 *
 * [materials]
 * skin = "Body"
 * cape = "material_3"
 * ```
 */
@Serializable
data class ModelMetadata(
    /** Load the model when resources load, rather than when something first asks for it. */
    val preload: Boolean = false,

    /** Whether instances of this model may be rejected by the camera frustum. */
    @SerialName("frustum-culling")
    val frustumCulling: Boolean = true,

    /** The animator this model wears; a `.animator` file, or an id registered from code. */
    @SerialName("animation-controller")
    val animationController: @Serializable(ForResourceLocation::class) ResourceLocation? = null,

    /**
     * Maps a display name to the original material name.
     */
    val materials: Map<String, String> = emptyMap(),
) {
    /** The name a material should answer to, given the name it was loaded with. */
    fun renameOf(loadedName: String): String? =
        materials.entries.firstOrNull { it.value == loadedName }?.key

    companion object {
        val EMPTY = ModelMetadata()

        private val toml = Toml { ignoreUnknownKeys = true }

        fun read(location: ResourceLocation, side: LogicalSide): ModelMetadata =
            read(location) { EngineAssets.readBytes(it, side) }

        internal fun read(location: ResourceLocation, readBytes: (ResourceLocation) -> ByteArray?): ModelMetadata {
            for (file in listOf(CompanionMeta.indexLocation(location), CompanionMeta.legacyMetadataLocation(location))) {
                val bytes = runCatching { readBytes(file) }
                    .onFailure { HollowEngine.LOGGER.warn("Could not read model metadata '{}'", file, it) }
                    .getOrNull() ?: continue
                return parse(bytes.decodeToString(), location.toString())
            }
            return EMPTY
        }

        /** Parses [source]; anything unreadable is reported and treated as no metadata at all. */
        fun parse(source: String, name: String): ModelMetadata {
            if (source.isBlank()) return EMPTY
            return try {
                toml.decodeFromString(serializer(), source)
            } catch (e: Exception) {
                HollowEngine.LOGGER.warn("Could not read model metadata '{}': {}", name, e.message)
                EMPTY
            }
        }

        /** Formats [metadata] as TOML suitable for `<model>.hemeta/index.toml`. */
        fun format(metadata: ModelMetadata): String = toml.encodeToString(serializer(), metadata)
    }
}
