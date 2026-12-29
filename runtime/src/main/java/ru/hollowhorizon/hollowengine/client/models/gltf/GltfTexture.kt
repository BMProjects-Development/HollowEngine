package ru.hollowhorizon.hollowengine.client.models.gltf

import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.utils.math.Vec2f
import ru.hollowhorizon.hollowengine.common.utils.rl
import kotlin.math.cos
import kotlin.math.sin

private const val IMAGE_PREFIX = "/unnamed_texture_"

/** Qualify old prefab references only against their own imported channel, never a global alias. */
internal inline fun Map<String, TextureSource>.resolveEmbeddedTextures(imported: (String) -> TextureSource?): Map<String, TextureSource> {
    var changed: MutableMap<String, TextureSource>? = null
    for ((key, binding) in this) {
        val reference = (binding as? TextureSource.Asset)?.location ?: continue
        val index = reference.lastIndexOf(IMAGE_PREFIX)
        if (index < 0) continue
        val source = (imported(key) as? TextureSource.Asset)?.location ?: continue
        if (source == reference) continue
        val model = source.substringBeforeLast(IMAGE_PREFIX, "")
        val path = model.removeSuffix(".gz")
        if (!path.endsWith(".glb") && !path.endsWith(".gltf")) continue
        val folder = reference.substring(0, index)
        if (folder.substringBefore(':') != path.substringBefore(':')) continue
        val modelPath = path.substringAfter(':')
        val directory = folder.substringAfter(':')
        if (directory != modelPath.substringBeforeLast('.') && directory != modelPath.substringBefore('.')) continue
        val image = reference.substring(index + IMAGE_PREFIX.length).toIntOrNull() ?: continue
        if (image < 0) continue
        if (changed == null) changed = toMutableMap()
        changed[key] = TextureSource.Asset("$model$IMAGE_PREFIX$image")
    }
    return changed ?: this
}

@Serializable
data class GltfTexture(
    val sampler: Int = -1,
    val source: Int = 0,
    val name: String? = null,
) {
    @Transient
    lateinit var imageRef: GltfImage

    @Transient
    var samplerRef: GltfSampler? = null

    private fun textureId(location: ResourceLocation): ResourceLocation {
        val uri = imageRef.uri
        if (uri != null && !uri.startsWith("data:", true)) return uri.lowercase().rl
        // The entire model ID identifies the embedded image, including format and compression.
        return location.withPath("${location.path}$IMAGE_PREFIX$source")
    }

    @Serializable
    data class Info(
        val index: Int,
        val strength: Float = 1f,
        val texCoord: Int = 0,
        val scale: Float = 1f,
        val extensions: Extensions? = null,
    ) {
        val transformTexCoord: Int
            get() = extensions?.textureTransform?.texCoord?.takeIf { it >= 0 } ?: texCoord

        val transform: TextureTransform? get() = extensions?.textureTransform?.takeUnless { it.isIdentity }

        fun getTexture(gltfFile: GltfFile, location: ResourceLocation, side: LogicalSide): ResourceLocation {
            val texture = gltfFile.textures[index]
            val id = texture.textureId(location)
            if (side == LogicalSide.CLIENT) texture.imageRef.register(id)
            return id
        }
    }

    @Serializable
    data class Extensions(
        @SerialName("KHR_texture_transform") val textureTransform: TextureTransform? = null,
    )

    /**
     * `KHR_texture_transform`: an affine transform of the UVs, written as translate * rotate * scale.
     */
    @Serializable
    data class TextureTransform(
        val offset: List<Float> = listOf(0f, 0f),
        val rotation: Float = 0f,
        val scale: List<Float> = listOf(1f, 1f),
        val texCoord: Int = -1,
    ) {
        private val offsetX get() = offset.getOrElse(0) { 0f }
        private val offsetY get() = offset.getOrElse(1) { 0f }
        private val scaleX get() = scale.getOrElse(0) { 1f }
        private val scaleY get() = scale.getOrElse(1) { 1f }

        val isIdentity: Boolean
            get() = offsetX == 0f && offsetY == 0f && rotation == 0f && scaleX == 1f && scaleY == 1f

        fun apply(u: Float, v: Float): Vec2f {
            val cos = cos(rotation)
            val sin = sin(rotation)
            return Vec2f(
                offsetX + cos * scaleX * u + sin * scaleY * v,
                offsetY - sin * scaleX * u + cos * scaleY * v,
            )
        }
    }
}

