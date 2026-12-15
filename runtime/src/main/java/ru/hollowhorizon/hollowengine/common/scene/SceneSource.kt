package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.api.schema.SchemaCopyable
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter

/**
 * Reference to a reusable asset (`*.prefab` or imported 3D model) mounted onto a [SceneObject].
 *
 * The referenced prefab expands its imported children and default components into the owning node without baking
 * them into saves; only the source reference and instance overrides are persisted.
 */
@Serializable(with = SceneSourceSerializer::class)
data class SceneSource(val location: String) : SchemaCopyable {
    override fun copyForSchema(): SceneSource = this

    val isModelAsset: Boolean
        get() = ResourceLocation.tryParse(location)?.let(ModelPrefabImporter::isModelAsset)
            ?: ModelPrefabImporter.isModelPath(location)
}

internal object SceneSourceSerializer : KSerializer<SceneSource> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("SceneSource", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: SceneSource) {
        encoder.encodeString(value.location)
    }

    override fun deserialize(decoder: Decoder): SceneSource = SceneSource(decoder.decodeString())
}
