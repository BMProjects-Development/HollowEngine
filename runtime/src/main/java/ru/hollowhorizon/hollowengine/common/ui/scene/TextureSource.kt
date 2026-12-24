package ru.hollowhorizon.hollowengine.common.ui.scene

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.api.schema.SchemaCopyable
import ru.hollowhorizon.hollowengine.common.scene.*

/** A persistent color image binding. Render targets and pass results stay local to the render view. */
@Serializable
sealed interface TextureSource : SchemaCopyable {
    @Serializable
    @SerialName("asset")
    data class Asset(val location: String) : TextureSource {
        override fun copyForSchema() = this
    }

    @Serializable
    @SerialName("output")
    data class Output(val target: ComponentAddress, val output: String) : TextureSource {
        override fun copyForSchema() = copy(target = target.copyForSchema())

        fun resolve(from: SceneObject): TextureProvider? =
            target.resolve<TextureProvider>(from)?.takeIf { output in it.textureOutputs }
    }
}

/** Stable output keys are available to the editor and server. Only a client presentation requests pixels. */
interface TextureProvider {
    val textureOutputs: Set<String> get() = COLOR
    fun texture(output: String, context: TextureContext): ResourceLocation?

    companion object {
        internal val COLOR = setOf("color")
    }
}

internal fun Any.declaredTextureOutputs(): Set<String> = when {
    this is TextureProvider -> textureOutputs
    this is ComponentConfig && isType<TextureProvider>() -> TextureProvider.COLOR
    else -> emptySet()
}

fun interface TextureContext {
    fun surface(surface: UiSurface): ResourceLocation?
    fun camera(camera: SceneCamera): ResourceLocation? = null
}

fun <T> SceneObject.textureSource(provider: T, output: String = "color"): TextureSource.Output
    where T : Component, T : TextureProvider {
    require(output in provider.textureOutputs) { "Unknown texture output '$output'" }
    return TextureSource.Output(componentAddressOf(provider), output)
}
