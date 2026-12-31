package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import com.mojang.blaze3d.platform.GlStateManager
import org.joml.Vector2f
import org.joml.Vector3f
import org.joml.Vector4f
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL33.*
import org.lwjgl.system.MemoryStack
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.models.internal.ModelTexture
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.shadergraph.ModelProperties
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr.FRAME_UNIFORM
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraphCode
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraphProperty
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderInput as GraphInput
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderType
import ru.hollowhorizon.hollowengine.client.shadergraph.defaults
import ru.hollowhorizon.hollowengine.client.shadergraph.propertyUniform

/** Declaring a draw input also supplies its writer. Only linked locations survive into the draw loop. */
internal class MaterialBindings(private val bindTexture: ((Int, Int) -> Unit)? = null) : ShaderResource {
    var depthOnly = false
    var emits: ((PbrMaterial) -> Boolean)? = null
    private var readsScene: ((PbrMaterial) -> Boolean)? = null
    private var sceneInputs = emptySet<ShaderInput>()
    private val foldedGroups = mutableListOf<Set<ShaderInput>>()
    private val slots = linkedMapOf<ShaderInput, (Int, PbrMaterial) -> Unit>()
    private val shared = linkedMapOf<ShaderInput, (Int) -> Unit>()
    private val inputs get() = slots.keys + shared.keys

    /** A driver may fold a generated expression away. If any input survives, the entire group is required. */
    fun expression(declare: MaterialBindings.() -> Unit): Set<ShaderInput> {
        val group = MaterialBindings(bindTexture).apply(declare)
        val inputs = group.inputs
        require(inputs.isNotEmpty() && group.foldedGroups.isEmpty())
        foldedGroups += inputs
        slots.putAll(group.slots)
        shared.putAll(group.shared)
        return inputs
    }

    fun scene(request: (PbrMaterial) -> Boolean, declare: MaterialBindings.() -> Unit) {
        check(readsScene == null)
        sceneInputs = expression(declare)
        readsScene = request
    }

    fun inactiveInputs(uniforms: Set<String>): Set<ShaderInput> = buildSet {
        for (group in foldedGroups) if (group.none { it.name in uniforms }) addAll(group)
    }

    inline fun <reified T : Any> uniform(name: String, noinline write: (Int, PbrMaterial) -> Unit) {
        slots[shaderParameter<T>(name, T::class, false, 1)] = write
    }

    /** Shared across every draw between apply() and clear(), including instanced batches. */
    inline fun <reified T : Any> sharedUniform(name: String, noinline write: (Int) -> Unit) {
        shared[shaderParameter<T>(name, T::class, false, 1)] = write
    }

    fun sharedTexture(name: String, image: () -> Int) {
        shared[TextureSampler(name)] = { unit -> bind(unit, image()) }
    }

    fun sampler(name: String, property: String, fallback: ModelTexture = ModelTexture.MISSING) {
        slots[TextureSampler(name)] = { unit, material ->
            val image = if (property == ModelProperties.ALBEDO) material.texture else material.maps[property] ?: fallback
            bind(unit, image.textureId())
        }
    }

    fun register(scope: ShaderPatchScope): List<ShaderInput> {
        scope.resource(this)
        return inputs.toList().onEach(scope::resource)
    }

    /** A standalone program has no host requirements. Unused surface channels can be optimized out. */
    fun standaloneInputs(): Set<ShaderInput> = inputs.also { declared ->
        for (input in declared) foldedGroups.add(setOf(input))
    }

    fun link(bindings: ShaderBindings): MaterialWriter {
        val units = mutableListOf<Int>()
        val inactive = inactiveInputs(bindings.activeUniforms)
        fun resolve(slot: ShaderInput) =
            if (slot is TextureSampler) bindings.textureUnit(slot).also(units::add) else bindings[slot]
        val setup = shared.filterKeys { it !in inactive }.map { (slot, write) ->
            val location = resolve(slot)
            Runnable { write(location) }
        }
        val actions = slots.filterKeys { it !in inactive }.map { (slot, write) ->
            val location = resolve(slot)
            val action: (PbrMaterial) -> Unit = { material -> write(location, material) }
            action
        }
        val window = if (FRAME_UNIFORM in bindings.activeUniforms) bindings.uniformLocation(FRAME_UNIFORM) else null
        return MaterialWriter(setup, actions, units.toIntArray(), readsScene.takeIf { sceneInputs.none(inactive::contains) }, emits, window, depthOnly)
    }

    fun properties(code: ShaderGraphCode) {
        if (GraphInput.TIME in code.inputs) uniform<Float>(GraphInput.TIME.glsl) { location, m ->
            glUniform1f(location, m.clipTime ?: TickHandler.renderSeconds)
        }
        for (property in code.properties) {
            val name = propertyUniform(property.name)
            when (property.type) {
                ShaderType.FLOAT -> uniform<Float>(name, property.writer())
                ShaderType.VEC2 -> uniform<Vector2f>(name, property.writer())
                ShaderType.VEC3 -> uniform<Vector3f>(name, property.writer())
                ShaderType.COLOR, ShaderType.VEC4 -> uniform<Vector4f>(name, property.writer())
                ShaderType.TEXTURE -> sampler(name, property.name, ModelTexture.parse(property.texture) ?: ModelTexture.MISSING)
                else -> error("Invalid parameter: $name")
            }
        }
    }

    private fun ShaderGraphProperty.writer(): (Int, PbrMaterial) -> Unit {
        if (type == ShaderType.FLOAT) return { location, material -> glUniform1f(location, material.scalar(this)) }
        val fallback = defaults()
        return { location, material ->
            val spec = material.surface
            val tint = if (name == ModelProperties.TINT) material.color else spec.colors[name]
            val v = spec.vectors[name] ?: fallback
            fun channel(i: Int) = v.getOrNull(i) ?: fallback[i]
            when (type) {
                ShaderType.VEC2 -> glUniform2f(location, channel(0), channel(1))
                ShaderType.VEC3 -> glUniform3f(location, tint?.r ?: channel(0), tint?.g ?: channel(1), tint?.b ?: channel(2))
                ShaderType.VEC4, ShaderType.COLOR -> glUniform4f(location, tint?.r ?: channel(0), tint?.g ?: channel(1),
                    tint?.b ?: channel(2), tint?.a ?: channel(3))
                else -> error("Cannot bind a $type as a uniform")
            }
        }
    }

    private fun bind(unit: Int, id: Int) {
        if (bindTexture != null) return bindTexture(unit, id)
        glActiveTexture(GL_TEXTURE0 + unit)
        glBindTexture(GL_TEXTURE_2D, id)
        glActiveTexture(GlStateManager._getActiveTexture())
    }
}

internal fun PbrMaterial.scalar(property: ShaderGraphProperty): Float =
    surface.arguments[property.name] ?: surface.vectors[property.name]?.singleOrNull() ?: property.default.firstOrNull() ?: 0f

internal class MaterialWriter(
    private val setup: List<Runnable>,
    private val actions: List<(PbrMaterial) -> Unit>,
    private val units: IntArray,
    val readsScene: ((PbrMaterial) -> Boolean)?,
    val emits: ((PbrMaterial) -> Boolean)?,
    val window: Int?,
    val depthOnly: Boolean,
) {
    fun write(material: PbrMaterial) {
        for (i in actions.indices) actions[i](material)
    }

    /** A sampler left by an earlier pass would override the material texture's wrap and filter settings. */
    fun <T> scoped(draw: () -> T): T {
        if (units.isEmpty()) {
            for (i in setup.indices) setup[i].run()
            return draw()
        }
        return MemoryStack.stackPush().use { stack ->
            val previous = glGetInteger(GL_ACTIVE_TEXTURE)
            val textures = stack.mallocInt(units.size)
            val caps = GL.getCapabilities()
            val samplers = if (caps.OpenGL33 || caps.GL_ARB_sampler_objects) stack.mallocInt(units.size) else null
            for (i in units.indices) {
                glActiveTexture(GL_TEXTURE0 + units[i])
                textures.put(i, glGetInteger(GL_TEXTURE_BINDING_2D))
                if (samplers != null) {
                    val sampler = glGetInteger(GL_SAMPLER_BINDING)
                    samplers.put(i, sampler)
                    if (sampler != 0) glBindSampler(units[i], 0)
                }
            }
            glActiveTexture(previous)
            try {
                for (i in setup.indices) setup[i].run()
                draw()
            } finally {
                for (i in units.indices) {
                    glActiveTexture(GL_TEXTURE0 + units[i])
                    glBindTexture(GL_TEXTURE_2D, textures[i])
                    if (samplers != null && samplers[i] != 0) glBindSampler(units[i], samplers[i])
                }
                glActiveTexture(previous)
            }
        }
    }
}
