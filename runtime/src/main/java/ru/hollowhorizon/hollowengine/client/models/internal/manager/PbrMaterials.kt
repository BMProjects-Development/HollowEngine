package ru.hollowhorizon.hollowengine.client.models.internal.manager

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.resources.ResourceManager
import net.minecraft.server.packs.resources.ResourceManagerReloadListener
import net.peanuuutz.tomlkt.Toml
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.api.ReloadListener
import ru.hollowhorizon.hollowengine.client.models.internal.ModelTexture
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.files.EngineAssets
import ru.hollowhorizon.hollowengine.common.models.TexturePresets
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.Side
import ru.hollowhorizon.hollowengine.common.utils.rl

@Serializable
private data class PbrMaterialDefinition(
    val texture: String? = null,
    val normal: String? = null,
    val specular: String? = null,
    val color: String? = null,
    val blend: String? = null,
    @SerialName("double_sided") val doubleSided: Boolean = false,
    val emissive: Boolean = false,
)

/**
 * Client-only registry of [PbrMaterial] definitions loaded from TOML files under
 * `assets/<namespace>/materials/**/*.pbr` through Minecraft's [ResourceManager]
 * (covering resource packs, project `assets/`, and addon `assets/`), as well as
 * programmatic registrations from addons.
 */
@ClientOnly
@ReloadListener(Side.CLIENT)
object PbrMaterials : ResourceManagerReloadListener {
    const val RESOURCE_FOLDER = "materials"
    const val EXTENSION = ".pbr"

    private val toml = Toml { ignoreUnknownKeys = true }
    private val loaded = LinkedHashMap<ResourceLocation, PbrMaterial>()
    private val registered = LinkedHashMap<ResourceLocation, PbrMaterial>()

    /** Incremented whenever loaded or registered materials change so cached mesh surfaces refresh. */
    var revision: Int = 0
        private set

    val ids: Set<ResourceLocation> get() = loaded.keys + registered.keys

    fun register(id: ResourceLocation, material: PbrMaterial) {
        val key = normalize(id)
        registered[key] = material.copyForInstance().apply {
            if (name.isEmpty()) name = key.toString()
        }
        revision++
    }

    fun unregister(id: ResourceLocation) {
        if (registered.remove(normalize(id)) != null) revision++
    }

    operator fun get(id: ResourceLocation): PbrMaterial? {
        val key = normalize(id)
        return registered[key] ?: loaded[key]
    }

    operator fun get(raw: String): PbrMaterial? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val parsed = ResourceLocation.tryParse(trimmed) ?: return null
        return get(parsed)
    }

    fun parse(text: String, name: String = ""): PbrMaterial {
        val clean = text.removePrefix("\uFEFF")
        val definition = if (clean.isBlank()) {
            PbrMaterialDefinition()
        } else {
            toml.decodeFromString(PbrMaterialDefinition.serializer(), clean)
        }
        return definition.toMaterial(name)
    }

    override fun onResourceManagerReload(resourceManager: ResourceManager) {
        loaded.clear()
        EngineAssets.onClientReload(resourceManager)
        EngineAssets.list(LogicalSide.CLIENT) { location ->
            location.path.endsWith(EXTENSION, ignoreCase = true) &&
                (location.path.startsWith("$RESOURCE_FOLDER/") || CompanionMeta.isInsideCompanionFolder(location.path))
        }.forEach { location ->
            try {
                val text = EngineAssets.readBytes(location, LogicalSide.CLIENT)?.decodeToString() ?: return@forEach
                loaded[location] = parse(text, name = location.toString())
            } catch (e: Exception) {
                HollowEngine.LOGGER.warn("Could not read PBR material {}: {}", location, e.message)
            }
        }
        revision++
    }

    /** Accepts `pack:materials/gold.pbr`, `pack:gold.pbr`, `pack:materials/gold`, `pack:gold`, and companion `.hemeta` PBR files. */
    private fun normalize(id: ResourceLocation): ResourceLocation {
        val path = id.path
        val isCompanion = CompanionMeta.isInsideCompanionFolder(path) ||
            path.startsWith("models/") || path.startsWith("prefabs/")
        val withFolder = if (isCompanion || path.startsWith("$RESOURCE_FOLDER/")) path else "$RESOURCE_FOLDER/$path"
        val withExtension =
            if (withFolder.endsWith(EXTENSION, ignoreCase = true)) withFolder else "$withFolder$EXTENSION"
        return if (withExtension == path) id else "${id.namespace}:$withExtension".rl
    }

    private fun PbrMaterialDefinition.toMaterial(name: String): PbrMaterial {
        val resolvedColor = color?.let { raw ->
            Color.fromHexOrNull(raw) ?: run {
                HollowEngine.LOGGER.warn("Invalid color '{}' in PBR material {}", raw, name.ifEmpty { "<inline>" })
                null
            }
        } ?: Color(1f, 1f, 1f, 1f)

        val resolvedBlend = blend?.trim()?.takeIf(String::isNotEmpty)?.let { raw ->
            PbrMaterial.Blend.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: run {
                HollowEngine.LOGGER.warn("Unknown blend '{}' in PBR material {}", raw, name.ifEmpty { "<inline>" })
                null
            }
        } ?: PbrMaterial.Blend.OPAQUE

        val trimmedTexture = texture?.trim()?.takeIf(String::isNotEmpty)
        val resolvedTexture = when {
            trimmedTexture == null -> ModelTexture.MISSING
            TexturePresets.isPreset(trimmedTexture) -> ModelTexture.Preset(trimmedTexture)
            else -> parseLocation(trimmedTexture, "texture", name)?.let(ModelTexture::of) ?: ModelTexture.MISSING
        }
        return PbrMaterial(
            name = name,
            color = resolvedColor,
            texture = resolvedTexture,
            normalTexture = parseLocation(normal, "normal", name) ?: PbrMaterial.MISSING_NORMAL,
            specularTexture = parseLocation(specular, "specular", name) ?: PbrMaterial.MISSING_SPECULAR,
            doubleSided = doubleSided,
            blend = resolvedBlend,
            emissive = emissive,
        )
    }

    private fun parseLocation(raw: String?, field: String, materialName: String): ResourceLocation? {
        val trimmed = raw?.trim()?.takeIf(String::isNotEmpty) ?: return null
        return ResourceLocation.tryParse(trimmed) ?: run {
            HollowEngine.LOGGER.warn(
                "Invalid {} location '{}' in PBR material {}",
                field,
                trimmed,
                materialName.ifEmpty { "<inline>" },
            )
            null
        }
    }
}
