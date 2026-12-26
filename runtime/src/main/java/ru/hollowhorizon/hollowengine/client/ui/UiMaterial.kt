package ru.hollowhorizon.hollowengine.client.ui

import ru.hollowhorizon.hollowengine.api.schema.SchemaCopyable
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderType
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterEffect
import ru.hollowhorizon.hollowengine.client.ui.style.UiPaint
import ru.hollowhorizon.hollowengine.common.ui.scene.TextureSource
import ru.hollowhorizon.hollowengine.common.utils.Color as EngineColor

/** A code-only binding retains its closure when a style is copied. */
sealed class MaterialBinding : SchemaCopyable {
    class Scalar internal constructor(val read: (Float) -> Float) : MaterialBinding()
    class Vector internal constructor(val width: Int, val read: (Float) -> List<Float>) : MaterialBinding()
    class Color internal constructor(val read: (Float) -> EngineColor) : MaterialBinding()
    class Texture internal constructor(val read: (Float) -> String) : MaterialBinding()

    internal fun accepts(type: ShaderType): Boolean = when (this) {
        is Scalar -> type == ShaderType.FLOAT
        is Vector -> type.width == width
        is Color -> type.width >= 3
        is Texture -> type == ShaderType.TEXTURE
    }

    final override fun copyForSchema() = this
}

/** One instance of a POST graph. Names match the properties declared in the material. */
class UiMaterialBuilder {
    private val assigned = mutableSetOf<String>()
    private val scalars = mutableMapOf<String, Float>()
    private val vectors = mutableMapOf<String, List<Float>>()
    private val textures = mutableMapOf<String, String>()
    private val providers = mutableMapOf<String, TextureSource.Output>()
    private val colors = mutableMapOf<String, EngineColor>()
    private val bindings = mutableMapOf<String, MaterialBinding>()

    private fun claim(key: String) {
        require(key.isNotBlank() && assigned.add(key)) { "Empty or duplicate material property '$key'" }
    }

    fun float(key: String, value: Float) {
        claim(key)
        require(value.isFinite()) { "Invalid number for '$key'" }
        scalars[key] = value
    }

    /** Evaluated on the render thread with the presentation time in seconds. Never serialized. */
    fun float(key: String, value: (Float) -> Float) {
        bind(key, MaterialBinding.Scalar(value))
    }

    fun vec2(key: String, x: Float, y: Float) = vector(key, listOf(x, y))
    fun vec3(key: String, x: Float, y: Float, z: Float) = vector(key, listOf(x, y, z))
    fun vec4(key: String, x: Float, y: Float, z: Float, w: Float) = vector(key, listOf(x, y, z, w))

    fun vec2(key: String, value: (Float) -> List<Float>) = bind(key, MaterialBinding.Vector(2, value))
    fun vec3(key: String, value: (Float) -> List<Float>) = bind(key, MaterialBinding.Vector(3, value))
    fun vec4(key: String, value: (Float) -> List<Float>) = bind(key, MaterialBinding.Vector(4, value))
    fun texture(key: String, value: (Float) -> String) = bind(key, MaterialBinding.Texture(value))
    fun color(key: String, value: (Float) -> EngineColor) = bind(key, MaterialBinding.Color(value))

    private fun bind(key: String, binding: MaterialBinding) {
        claim(key)
        bindings[key] = binding
    }

    internal fun vector(key: String, value: List<Float>) {
        claim(key)
        require(value.size in 2..4 && value.all(Float::isFinite)) { "Invalid vector for '$key'" }
        vectors[key] = value
    }

    fun texture(key: String, location: String) = texture(key, TextureSource.Asset(location))

    fun texture(key: String, source: TextureSource) {
        claim(key)
        when (source) {
            is TextureSource.Asset -> textures[key] = source.location
            is TextureSource.Output -> providers[key] = source
        }
    }

    fun color(key: String, value: EngineColor) {
        claim(key)
        colors[key] = value.snapshot()
    }

    internal fun build(name: String) = UiFilterEffect.Shader(name, scalars.toMap(), vectors.toMap(), textures.toMap(),
        colors.toMap(), bindings.toMap(), providers = providers.toMap())
}

fun material(name: String, init: UiMaterialBuilder.() -> Unit = {}) = UiMaterialBuilder().apply(init).build(name)
fun Modifier.background(material: UiFilterEffect.Shader) = background(UiPaint.Shader(material))
fun Modifier.background(name: String, init: UiMaterialBuilder.() -> Unit) = background(material(name, init))
fun Modifier.filter(name: String, init: UiMaterialBuilder.() -> Unit = {}) = filter(material(name, init))
fun Modifier.backdropFilter(name: String, init: UiMaterialBuilder.() -> Unit = {}) = backdropFilter(material(name, init))
