package ru.hollowhorizon.hollowengine.client.models.internal

import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.HollowEngine.MODID
import ru.hollowhorizon.hollowengine.client.shadergraph.ModelProperties
import ru.hollowhorizon.hollowengine.client.textures.SceneTextures
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.animation.ClipClock
import ru.hollowhorizon.hollowengine.common.models.MaterialBlend
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.rl

/** Model draw data. A submitted batch owns a sampled value, including its local clip cursor. */
data class PbrMaterial(
    val name: String = "",
    val color: Color = Color.WHITE,
    val texture: ModelTexture = ModelTexture.MISSING,
    val normalTexture: ResourceLocation = MISSING_NORMAL,
    val specularTexture: ResourceLocation = MISSING_SPECULAR,
    val doubleSided: Boolean = false,
    val blend: MaterialBlend = MaterialBlend.OPAQUE,
    val emissive: Boolean = false,
    val surface: MaterialSpec = MaterialSpec(),
    val depthTest: Boolean = true,
    val depthWrite: Boolean = blend == MaterialBlend.OPAQUE,
    val alphaCutoff: Float = 0.1f,
    val castShadow: Boolean = true,
    val clipTime: Float? = null,
    internal val clipClock: ClipClock? = null,
    internal val textureOwner: SceneObject? = null,
    internal val maps: Map<String, ModelTexture> = surface.auxiliaryMaps(normalTexture, specularTexture),
    /** Texture pixels are client-only. An inferred blend mode must stay out of replicated overrides. */
    internal val blendFromTexture: Boolean = false,
    internal val hasSurface: Boolean = true,
    internal val hasVolume: Boolean = false,
    internal val hasVertexOffset: Boolean = false,
) {
    val isTranslucent: Boolean get() = blend != MaterialBlend.OPAQUE

    internal fun withTexture(image: ModelTexture): PbrMaterial = copy(
        texture = image,
        surface = surface.copy(textures = image.reference?.let { surface.textures + (ModelProperties.ALBEDO to TextureSource.Asset(it)) }
            ?: surface.textures - ModelProperties.ALBEDO),
    )

    /** Snapshot component outputs before batching. Resolving a camera or UI during shader binding would change GL state. */
    internal inline fun sampleTextures(resolve: (TextureSource.Output) -> ResourceLocation?): PbrMaterial {
        var albedo = texture
        var channels: MutableMap<String, ModelTexture>? = null
        for ((key, output) in surface.textures) {
            if (output !is TextureSource.Output) continue
            val image = resolve(output)?.let(ModelTexture::of) ?: continue
            if (key == ModelProperties.ALBEDO) albedo = image
            else {
                if (channels == null) channels = maps.toMutableMap()
                channels[key] = image
            }
        }
        return copy(textureOwner = null, texture = albedo, maps = channels ?: maps)
    }

    private var lastSample: PbrMaterial? = null

    private fun sampleTime(): PbrMaterial {
        val clock = clipClock ?: return this
        val seconds = clock.seconds
        return lastSample?.takeIf { it.clipTime == seconds }
            ?: copy(clipTime = seconds, clipClock = null).also { lastSample = it }
    }

    internal fun forDraw(opacity: Float, wireframe: Boolean): PbrMaterial {
        val timed = sampleTime()
        val sampled = textureOwner?.let { owner ->
            timed.sampleTextures { output -> SceneTextures.resolve(owner, output) }
        } ?: timed
        val material = if (wireframe) sampled.withTexture(ModelTexture.MISSING) else sampled
        if (opacity >= 1f) return material
        val faded = color.mulAlpha(opacity)
        return material.copy(
            color = faded,
            surface = material.surface.copy(colors = material.surface.colors + (ModelProperties.TINT to faded)),
            blend = if (blend == MaterialBlend.OPAQUE) MaterialBlend.BLEND else blend,
            depthWrite = surface.state.depthWrite ?: false,
            doubleSided = true,
        )
    }

    companion object {
        val MISSING_TEXTURE = "$MODID:default_color_map".rl
        val MISSING_NORMAL = "$MODID:default_normal_map".rl
        val MISSING_SPECULAR = "$MODID:default_specular_map".rl
    }
}

internal fun ModelTexture?.hasNormalMap(): Boolean =
    this != null && !(this is ModelTexture.Resource && location == PbrMaterial.MISSING_NORMAL)

/** Resolve asset names once. Animated textures and player skin presets still supply their current GL ID. */
internal fun MaterialSpec.auxiliaryMaps(normal: ResourceLocation, specular: ResourceLocation): Map<String, ModelTexture> =
    buildMap {
        for ((key, path) in textures) {
            if (key != ModelProperties.ALBEDO && path is TextureSource.Asset) ModelTexture.parse(path.location)?.let { put(key, it) }
        }
        getOrPut(ModelProperties.NORMAL_MAP) { ModelTexture.of(normal) }
        getOrPut(ModelProperties.SPECULAR_MAP) { ModelTexture.of(specular) }
    }
