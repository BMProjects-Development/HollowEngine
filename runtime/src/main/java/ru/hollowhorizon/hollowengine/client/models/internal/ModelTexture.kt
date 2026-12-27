package ru.hollowhorizon.hollowengine.client.models.internal

import net.minecraft.client.Minecraft
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.manager.MaterialSources
import ru.hollowhorizon.hollowengine.common.models.TexturePresets

/** A model-owned or material-bound texture. Creation and destruction of custom GL resources happen on the render thread. */
interface ModelTexture : AutoCloseable {
    val animated: Boolean get() = false

    fun textureId(): Int

    fun resourceLocation(): ResourceLocation? = null

    val reference: String? get() = resourceLocation()?.toString()

    override fun close() = Unit

    data class Resource(val location: ResourceLocation) : ModelTexture {
        override fun textureId(): Int = Minecraft.getInstance().textureManager.getTexture(location).id

        override fun resourceLocation(): ResourceLocation = location

        override fun toString(): String = location.toString()
    }

    data class Preset(val preset: String) : ModelTexture {
        internal val source = TexturePresets.parse(preset)

        override fun textureId(): Int = Minecraft.getInstance().textureManager.getTexture(resourceLocation()).id

        override fun resourceLocation(): ResourceLocation =
            source?.let { MaterialSources.resolveTexture(it) } ?: PbrMaterial.MISSING_TEXTURE

        override val reference: String get() = preset

        override fun toString(): String = preset
    }

    companion object {
        val MISSING: ModelTexture = Resource(PbrMaterial.MISSING_TEXTURE)

        fun of(location: ResourceLocation): ModelTexture =
            if (location == PbrMaterial.MISSING_TEXTURE) MISSING else Resource(location)

        fun parse(raw: String?): ModelTexture? {
            val trimmed = raw?.trim()?.takeIf(String::isNotEmpty) ?: return null
            if (trimmed.startsWith('#')) return Preset(trimmed).takeIf { it.source != null }
            return ResourceLocation.tryParse(trimmed)?.let(::of)
        }
    }
}
