package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import net.minecraft.Util
import org.joml.Vector2f
import org.joml.Vector3f
import org.joml.Vector4f
import org.lwjgl.opengl.GL33.*
import ru.hollowhorizon.hollowengine.client.models.internal.ModelTexture
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.shadergraph.ModelProperties
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraphCode
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraphProperty
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderInput as GraphInput
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderType
import ru.hollowhorizon.hollowengine.client.shadergraph.defaults
import ru.hollowhorizon.hollowengine.client.shadergraph.propertyUniform

/** A single material program may draw many materials between two shader binds. */
internal class MaterialBindings(
    private val slots: List<ShaderInput>,
    private val properties: List<ShaderGraphProperty>,
) : ShaderResource {
    fun link(bindings: ShaderBindings): MaterialWriter {
        val actions = slots.map { slot ->
            val location = bindings[slot]
            val unit = if (slot is TextureSampler) bindings.textureUnit(slot) else -1
            val property = properties.find { propertyUniform(it.name) == slot.name }
            if (property != null) property.writer(location, unit) else modelWriter(slot.name, location, unit)
        }
        return MaterialWriter(actions, slots.filterIsInstance<TextureSampler>().map { bindings.textureUnit(it) }.toIntArray())
    }

    private fun modelWriter(name: String, location: Int, unit: Int): (PbrMaterial) -> Unit = when (name) {
        "sg_time" -> { m -> glUniform1f(location, m.clipTime ?: (Util.getMillis() % 86_400_000L) / 1000f) }
        GraphInput.BASE_CUTOFF.glsl -> { m -> glUniform1f(location, m.alphaCutoff) }
        "sg_metalRough" -> { m -> glUniform2f(location,
            m.surface.arguments[ModelProperties.METALLIC] ?: ModelProperties.DEFAULT_METALLIC,
            m.surface.arguments[ModelProperties.ROUGHNESS] ?: ModelProperties.DEFAULT_ROUGHNESS) }
        "sg_normalScale" -> { m -> glUniform1f(location, m.surface.arguments[ModelProperties.NORMAL_SCALE] ?: ModelProperties.DEFAULT_NORMAL_SCALE) }
        "sg_aoStrength" -> { m -> glUniform1f(location, m.surface.arguments[ModelProperties.OCCLUSION_STRENGTH] ?: ModelProperties.DEFAULT_OCCLUSION_STRENGTH) }
        "sg_emissionFactor" -> { m ->
            val c = m.surface.colors[ModelProperties.EMISSION]
            val v = m.surface.vectors[ModelProperties.EMISSION]
            val scale = m.surface.arguments[ModelProperties.EMISSION_STRENGTH] ?: ModelProperties.DEFAULT_EMISSION_STRENGTH
            glUniform3f(location,
                (c?.r ?: v?.getOrNull(0) ?: 0f) * scale,
                (c?.g ?: v?.getOrNull(1) ?: 0f) * scale,
                (c?.b ?: v?.getOrNull(2) ?: 0f) * scale,
            )
        }
        "sg_normalMap" -> { m -> bind(unit, m.map(ModelProperties.NORMAL_MAP)) }
        "sg_mrMap" -> { m -> bind(unit, m.map(ModelProperties.METALLIC_ROUGHNESS_MAP)) }
        "sg_aoMap" -> { m -> bind(unit, m.map(ModelProperties.OCCLUSION_MAP)) }
        "sg_emissionMap" -> { m -> bind(unit, m.map(ModelProperties.EMISSION_MAP)) }
        else -> error("Unbound model input: $name")
    }

    private fun PbrMaterial.map(name: String, default: ModelTexture = ModelTexture.MISSING) =
        if (name == ModelProperties.ALBEDO) texture else maps[name] ?: default

    private fun ShaderGraphProperty.writer(location: Int, unit: Int): (PbrMaterial) -> Unit {
        val fallback = defaults()
        val image = if (type == ShaderType.TEXTURE) ModelTexture.parse(texture) ?: ModelTexture.MISSING else null
        return { material ->
            val spec = material.surface
            val tint = if (name == ModelProperties.TINT) material.color else spec.colors[name]
            val v = spec.vectors[name] ?: fallback
            fun channel(i: Int) = v.getOrNull(i) ?: fallback[i]
            when (type) {
                ShaderType.FLOAT -> glUniform1f(location, spec.arguments[name] ?: channel(0))
                ShaderType.VEC2 -> glUniform2f(location, channel(0), channel(1))
                ShaderType.VEC3 -> glUniform3f(location, tint?.r ?: channel(0), tint?.g ?: channel(1), tint?.b ?: channel(2))
                ShaderType.VEC4, ShaderType.COLOR -> glUniform4f(location, tint?.r ?: channel(0), tint?.g ?: channel(1),
                    tint?.b ?: channel(2), tint?.a ?: channel(3))
                ShaderType.TEXTURE -> bind(unit, material.map(name, checkNotNull(image)))
                else -> error("Cannot bind a $type as a uniform")
            }
        }
    }

    private fun bind(unit: Int, texture: ModelTexture) {
        val id = texture.textureId()
        glActiveTexture(GL_TEXTURE0 + unit)
        glBindTexture(GL_TEXTURE_2D, id)
        glActiveTexture(GL_TEXTURE0)
    }
}

internal class MaterialWriter(private val actions: List<(PbrMaterial) -> Unit>, private val units: IntArray) {
    fun write(material: PbrMaterial) {
        for (action in actions) action(material)
    }

    fun <T> scoped(draw: () -> T): T {
        if (units.isEmpty()) return draw()
        val previous = glGetInteger(GL_ACTIVE_TEXTURE)
        val bindings = IntArray(units.size) { i ->
            glActiveTexture(GL_TEXTURE0 + units[i])
            glGetInteger(GL_TEXTURE_BINDING_2D)
        }
        glActiveTexture(previous)
        return try {
            draw()
        } finally {
            for (i in units.indices) {
                glActiveTexture(GL_TEXTURE0 + units[i])
                glBindTexture(GL_TEXTURE_2D, bindings[i])
            }
            glActiveTexture(previous)
        }
    }
}

internal fun ShaderPatchScope.modelInputs(code: ShaderGraphCode): List<ShaderInput> {
    val slots = buildList {
        val inputs = code.inputs
        if (GraphInput.TIME in inputs) add(uniform<Float>("sg_time"))
        if (GraphInput.BASE_CUTOFF in inputs || code.inheritsCutoff) add(uniform<Float>(GraphInput.BASE_CUTOFF.glsl))
        if (GraphInput.BASE_METALLIC in inputs || GraphInput.BASE_ROUGHNESS in inputs) {
            add(uniform<Vector2f>("sg_metalRough"))
            add(sampler2D("sg_mrMap"))
        }
        if (GraphInput.BASE_NORMAL in inputs) {
            add(uniform<Float>("sg_normalScale"))
            add(sampler2D("sg_normalMap"))
        }
        if (GraphInput.BASE_OCCLUSION in inputs) {
            add(uniform<Float>("sg_aoStrength"))
            add(sampler2D("sg_aoMap"))
        }
        if (GraphInput.BASE_EMISSION in inputs) {
            add(uniform<Vector3f>("sg_emissionFactor"))
            add(sampler2D("sg_emissionMap"))
        }
        for (property in code.properties) {
            val name = propertyUniform(property.name)
            add(when (property.type) {
                ShaderType.FLOAT -> uniform<Float>(name)
                ShaderType.VEC2 -> uniform<Vector2f>(name)
                ShaderType.VEC3 -> uniform<Vector3f>(name)
                ShaderType.COLOR, ShaderType.VEC4 -> uniform<Vector4f>(name)
                ShaderType.TEXTURE -> sampler2D(name)
                else -> error("Invalid parameter: $name")
            })
        }
    }
    resource(MaterialBindings(slots, code.properties))
    return slots
}
