package ru.hollowhorizon.hollowengine.common.textures

import java.lang.annotation.Inherited
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.api.schema.SchemaCopyable
import ru.hollowhorizon.hollowengine.common.models.MaterialInstance
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSurface

/** A persistent texture binding. Render targets and pass results stay local to the render view. */
@Serializable(with = TextureBindingSerializer::class)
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

/** Collect references for scene dependencies without resolving client-side textures. */
interface TextureConsumer {
    fun textureInputs(): Collection<TextureSource>
}

/** Static output names are also available on prefab configurations without a live component. */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@Inherited
annotation class TextureOutputs(vararg val names: String)

/** Stable output keys are available to the editor and server. Only a client presentation requests pixels. */
interface TextureProvider {
    val textureOutputs: Set<String> get() = declared.get(javaClass)
    fun texture(output: String, context: TextureContext): ResourceLocation?

    /** Dimensions are metadata, available without drawing the output or querying OpenGL. */
    fun textureSize(output: String): Pair<Int, Int>? = null

    companion object {
        internal val declared = object : ClassValue<Set<String>>() {
            override fun computeValue(type: Class<*>): Set<String> {
                val keys = type.getAnnotation(TextureOutputs::class.java)?.names ?: return setOf("color")
                require(keys.isNotEmpty() && keys.none(String::isBlank) && keys.distinct().size == keys.size)
                return keys.toSet()
            }
        }
    }
}

internal fun Any.declaredTextureOutputs(): Set<String> = when {
    this is TextureProvider -> textureOutputs
    this is ComponentConfig && isType<TextureProvider>() -> TextureProvider.declared.get(componentClass)
    else -> emptySet()
}

internal fun Component.availableTexture(consumer: Scene): Boolean {
    val node = sceneObject ?: return false
    if (!node.isActive && !(this is SharedTemplateComponent && isActive)) return false
    if (!node.isVisible || node.component(componentId) !== this || !node.componentEnabled(componentId)) return false
    if (node.scene === consumer) return true
    if (node.scene.context.side != consumer.context.side) return false
    val host = node.scene.extensionOrNull<Entity>() ?: return false
    val viewer = consumer.extensionOrNull<Entity>() ?: return false
    return !host.isRemoved && !viewer.isRemoved && host.level() === viewer.level()
}

fun interface TextureContext {
    fun surface(surface: UiSurface): ResourceLocation?
    fun camera(camera: SceneCamera): ResourceLocation? = null
    fun material(material: MaterialInstance, output: String): ResourceLocation? = null
}

fun <T> SceneObject.textureSource(provider: T, output: String = "color"): TextureSource.Output
    where T : Component, T : TextureProvider {
    require(output in provider.textureOutputs) { "Unknown texture output '$output'" }
    return TextureSource.Output(componentAddressOf(provider), output)
}
