package ru.hollowhorizon.hollowengine.client.models.internal

import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.client.shadergraph.ModelProperties
import ru.hollowhorizon.hollowengine.common.models.MaterialInstance
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.models.ModelMetadata
import java.util.*

/**
 * Every material the model draws with, whether it is listed up front or only reached through a mesh.
 */
fun Model.allMaterials(): List<PbrMaterial> {
    val seen = Collections.newSetFromMap(IdentityHashMap<PbrMaterial, Boolean>())
    val result = ArrayList<PbrMaterial>()

    fun add(material: PbrMaterial) {
        if (seen.add(material)) result += material
    }

    materials.forEach(::add)
    walkNodes().mapNotNull { it.mesh }.flatMap { it.primitives }.map { it.material }.forEach(::add)
    return result
}

internal fun PbrMaterial.importName(index: Int) = name.ifBlank { "material_$index" }

/** A component address follows the original material, even if a .hemeta alias or instance name changes. */
internal fun Model.indexMaterials(): Map<UUID, PbrMaterial> = buildMap {
    val occurrences = mutableMapOf<String, Int>()
    allMaterials().forEachIndexed { index, material ->
        val name = material.importName(index)
        val occurrence = occurrences.getOrDefault(name, 0)
        occurrences[name] = occurrence + 1
        val id = UUID.nameUUIDFromBytes("hollowengine:material/$name/$occurrence".toByteArray())
        put(id, material)
    }
}

internal fun Model.forEachMaterial(metadata: ModelMetadata, visit: (UUID, () -> MaterialInstance) -> Unit) {
    importedMaterials.entries.forEachIndexed { index, (id, material) ->
        val name = materialNames[index]
        val displayName = metadata.renameOf(name) ?: name
        visit(id) { MaterialInstance(displayName, material.specification()) }
    }
}

internal fun PbrMaterial.specification(): MaterialSpec = surface.copy(
    colors = surface.colors + (ModelProperties.TINT to color.snapshot()),
    textures = buildMap {
        putAll(surface.textures)
        if (texture != ModelTexture.MISSING) texture.reference?.let { put(ModelProperties.ALBEDO, TextureSource.Asset(it)) }
        if (normalTexture != PbrMaterial.MISSING_NORMAL) putIfAbsent(ModelProperties.NORMAL_MAP, TextureSource.Asset(normalTexture.toString()))
        if (specularTexture != PbrMaterial.MISSING_SPECULAR) putIfAbsent(ModelProperties.SPECULAR_MAP, TextureSource.Asset(specularTexture.toString()))
    },
    state = surface.state.copy(blend = blend.takeUnless { blendFromTexture }, cull = !doubleSided, alphaCutoff = alphaCutoff),
)
