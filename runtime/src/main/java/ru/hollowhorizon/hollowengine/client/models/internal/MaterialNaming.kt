package ru.hollowhorizon.hollowengine.client.models.internal

import ru.hollowhorizon.hollowengine.client.shadergraph.ModelProperties
import ru.hollowhorizon.hollowengine.common.models.MaterialInstance
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.models.MaterialState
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

/** Duplicate labels are legal. Renaming a label in .hemeta never invalidates a component address. */
internal class ModelMaterialSlots(model: Model) {
    class Slot(val id: UUID, val name: String, val source: PbrMaterial) {
        fun create(metadata: ModelMetadata) = MaterialInstance(metadata.renameOf(name) ?: name, source.specification())
    }

    private val bySource = IdentityHashMap<PbrMaterial, Slot>()
    val slots = buildList {
        val occurrences = mutableMapOf<String, Int>()
        model.allMaterials().forEachIndexed { index, material ->
            val name = material.name.ifBlank { "material_$index" }
            val occurrence = occurrences.getOrDefault(name, 0)
            occurrences[name] = occurrence + 1
            val id = UUID.nameUUIDFromBytes("hollowengine:material/$name/$occurrence".toByteArray())
            val slot = Slot(id, name, material)
            bySource[material] = slot
            add(slot)
        }
    }
    private val byId = slots.associateBy(Slot::id)

    operator fun get(source: PbrMaterial): Slot = bySource.getValue(source)
    operator fun get(id: UUID): Slot? = byId[id]
}

internal fun PbrMaterial.specification(): MaterialSpec = surface.copy(
    colors = surface.colors + (ModelProperties.TINT to color.snapshot()),
    textures = buildMap {
        putAll(surface.textures)
        if (texture != ModelTexture.MISSING) texture.reference?.let { put(ModelProperties.ALBEDO, it) }
        if (normalTexture != PbrMaterial.MISSING_NORMAL) put(ModelProperties.NORMAL_MAP, normalTexture.toString())
        if (specularTexture != PbrMaterial.MISSING_SPECULAR) put(ModelProperties.SPECULAR_MAP, specularTexture.toString())
    },
    state = MaterialState(blend = blend, cull = !doubleSided, alphaCutoff = alphaCutoff),
)
