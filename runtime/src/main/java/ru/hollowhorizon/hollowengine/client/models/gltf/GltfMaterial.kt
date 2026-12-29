package ru.hollowhorizon.hollowengine.client.models.gltf

import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.models.internal.ModelTexture
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.shadergraph.ModelProperties
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.MaterialBlend
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.utils.Color

data class BakedUvTransform(val texCoord: Int, val transform: GltfTexture.TextureTransform)

@Serializable
data class GltfMaterial(
    val name: String? = null,
    val pbrMetallicRoughness: PbrMetallicRoughness = PbrMetallicRoughness(),
    val normalTexture: GltfTexture.Info? = null,
    val occlusionTexture: GltfTexture.Info? = null,
    val emissiveTexture: GltfTexture.Info? = null,
    val emissiveFactor: List<Float>? = null,
    val alphaMode: String = "OPAQUE",
    val alphaCutoff: Float = 0.5f,
    val doubleSided: Boolean = false,
    val extensions: Extensions? = null,
) {
    @Serializable
    data class Extensions(
        @SerialName("KHR_materials_emissive_strength") val emission: EmissiveStrength? = null,
    )

    @Serializable
    data class EmissiveStrength(val emissiveStrength: Float = ModelProperties.DEFAULT_EMISSION_STRENGTH)


    private val textureInfos: List<GltfTexture.Info>
        get() = listOfNotNull(
            pbrMetallicRoughness.baseColorTexture,
            emissiveTexture,
            normalTexture,
            occlusionTexture,
            pbrMetallicRoughness.metallicRoughnessTexture,
        )

    fun uvTransform(): BakedUvTransform? {
        val declared = textureInfos.mapNotNull { info ->
            info.transform?.let { BakedUvTransform(info.transformTexCoord, it) }
        }
        val baked = declared.firstOrNull() ?: return null
        if (declared.any { it != baked }) {
            HollowEngine.LOGGER.warn(
                "Material '$name' gives its textures different KHR_texture_transform values; only the first is baked into the mesh",
            )
        }
        return baked
    }

    fun toMaterial(file: GltfFile, location: ResourceLocation, index: Int, side: LogicalSide): PbrMaterial {
        val pbr = pbrMetallicRoughness
        val factor = pbr.baseColorFactor
        val albedo = pbr.baseColorTexture?.getTexture(file, location, side)
        val normal = normalTexture?.getTexture(file, location, side)
        val emission = emissiveFactor?.let { Color(it[0], it[1], it[2]) } ?: Color(0f, 0f, 0f)
        val surface = MaterialSpec(
            arguments = mapOf(
                ModelProperties.METALLIC to pbr.metallicFactor,
                ModelProperties.ROUGHNESS to pbr.roughnessFactor,
                ModelProperties.NORMAL_SCALE to (normalTexture?.scale ?: 1f),
                ModelProperties.OCCLUSION_STRENGTH to (occlusionTexture?.strength ?: 1f),
                ModelProperties.EMISSION_STRENGTH to (extensions?.emission?.emissiveStrength
                    ?: ModelProperties.DEFAULT_EMISSION_STRENGTH),
            ),
            colors = mapOf(ModelProperties.EMISSION to emission),
            textures = buildMap {
                fun putMap(key: String, info: GltfTexture.Info?) {
                    if (info != null) put(key, TextureSource.Asset(info.getTexture(file, location, side).toString()))
                }
                putMap(ModelProperties.METALLIC_ROUGHNESS_MAP, pbr.metallicRoughnessTexture)
                putMap(ModelProperties.OCCLUSION_MAP, occlusionTexture)
                putMap(ModelProperties.EMISSION_MAP, emissiveTexture)
            },
        )
        return PbrMaterial(
            name = name?.takeIf(String::isNotBlank) ?: "material_$index",
            color = Color(factor[0], factor[1], factor[2], factor[3]),
            texture = albedo?.let(ModelTexture::of) ?: ModelTexture.MISSING,
            normalTexture = normal ?: PbrMaterial.MISSING_NORMAL,
            blend = if (alphaMode == "BLEND") MaterialBlend.BLEND else MaterialBlend.OPAQUE,
            alphaCutoff = if (alphaMode == "MASK") alphaCutoff else 0f,
            doubleSided = doubleSided,
            surface = surface,
        )
    }

    @Serializable
    data class PbrMetallicRoughness(
        val baseColorFactor: List<Float> = listOf(1f, 1f, 1f, 1f),
        val baseColorTexture: GltfTexture.Info? = null,
        val metallicFactor: Float = 1f,
        val roughnessFactor: Float = 1f,
        val metallicRoughnessTexture: GltfTexture.Info? = null,
    )
}
