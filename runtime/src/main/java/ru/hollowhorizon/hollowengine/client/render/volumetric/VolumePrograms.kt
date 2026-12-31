package ru.hollowhorizon.hollowengine.client.render.volumetric

import org.joml.Matrix4fc
import org.joml.Vector3f
import org.joml.Vector4fc
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL33.*
import org.lwjgl.opengl.GL43.GL_COMPUTE_SHADER
import org.lwjgl.system.MemoryStack
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.render.lighting.LocalLightInputs
import ru.hollowhorizon.hollowengine.client.render.lighting.SceneLightFrame
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.*
import ru.hollowhorizon.hollowengine.client.render.volumetric.geometry.VolumeMeshField
import ru.hollowhorizon.hollowengine.client.render.volumetric.geometry.VolumeMeshFields
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderInput as GraphInput

internal const val FULL_SCREEN = """
#version 330 core
void main() {
    vec2 p = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
}
"""
private const val SLICES = """
#version 330 core
uniform int he_First;
flat out int sliceId;
void main() {
    sliceId = gl_InstanceID + he_First;
    vec2 p = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
}
"""
private const val LAYERS = """
#version 330 core
layout(triangles) in;
layout(triangle_strip, max_vertices=3) out;
flat in int sliceId[];
flat out int he_Slice;
uniform ivec3 he_Crop;
void main() {
    for (int i=0; i<3; ++i) {
        he_Slice = sliceId[0];
        gl_Layer = sliceId[0] - he_Crop.z;
        gl_Position = gl_in[i].gl_Position;
        EmitVertex();
    }
    EndPrimitive();
}
"""

internal class VolumeProgram(
    source: String, geometry: String? = LAYERS, compute: Boolean = false,
) : AutoCloseable {
    val id = glCreateProgram()
    private val uniforms = mutableMapOf<String, Int>()
    init {
        check(id != 0)
        try {
            if (compute) LinkedShaderPatches.compileStage(id, GL_COMPUTE_SHADER, source)
            else {
                LinkedShaderPatches.compileStage(id, GL_VERTEX_SHADER, if (geometry != null) SLICES else FULL_SCREEN)
                if (geometry != null) LinkedShaderPatches.compileStage(id, GL_GEOMETRY_SHADER, geometry)
                LinkedShaderPatches.compileStage(id, GL_FRAGMENT_SHADER, source)
            }
            glLinkProgram(id)
            requireLinkedProgram(id)
        } catch (failure: Throwable) {
            glDeleteProgram(id)
            throw failure
        }
    }

    operator fun get(name: String): Int = uniforms.getOrPut(name) { glGetUniformLocation(id, name) }
    fun use() = glUseProgram(id)
    fun matrix(name: String, matrix: Matrix4fc) {
        val location = get(name)
        if (location >= 0) MemoryStack.stackPush().use { stack ->
            glUniformMatrix4fv(location, false, matrix.get(stack.mallocFloat(16)))
        }
    }
    fun vector(name: String, value: Vector4fc) = glUniform4f(get(name), value.x(), value.y(), value.z(), value.w())

    fun slices(grid: FroxelGrid, bounds: FroxelBounds, crop: FroxelBounds? = null) {
        val x = crop?.left ?: 0
        val y = crop?.bottom ?: 0
        glScissor(bounds.left - x, bounds.bottom - y, bounds.right - bounds.left, bounds.top - bounds.bottom)
        val start = grid.start(bounds)
        glUniform3i(get("he_Crop"), x, y, if (crop != null) grid.start(crop) else 0)
        glUniform1i(get("he_First"), start)
        glDrawArraysInstanced(GL_TRIANGLES, 0, 3, grid.end(bounds) - start)
    }
    override fun close() = glDeleteProgram(id)
}

internal class VolumeInjection(code: ShaderGraphCode, mesh: Boolean, selfShadow: Boolean) : AutoCloseable {
    private val depth = TextureSampler("he_DepthLimit")
    private val depthUnit: Int
    private var noiseUploaded = false
    private val field = TextureArraySampler("he_MeshField")
    private val vertices = BufferSampler("he_MeshVertices", 6)
    private val textures = mutableMapOf<Int, Int>()
    private val bindings = MaterialBindings { unit, texture -> textures[unit] = texture }
    private val program: VolumeProgram
    private val updates: Runnable?
    private val writer: MaterialWriter
    private val linked: ShaderBindings

    init {
        bindings.properties(code)
        if (GraphInput.MAIN_TEXTURE in code.inputs) bindings.sampler("Sampler0", ModelProperties.ALBEDO)
        val materialInputs = bindings.standaloneInputs()
        val inputs = buildList {
            add(depth)
            addAll(materialInputs)
            addAll(LocalLightInputs.inputs)
            if (mesh) {
                add(field)
                add(vertices)
            }
        }
        val extent = if (mesh) shaderSource("volumetric/mesh_extent.glsl") else ""
        val grid = shaderSource("volumetric/grid.glsl")
        val glsl = buildString {
            appendLine("#version 330 core")
            if (selfShadow) appendLine("#define HE_SELF_SHADOW")
            for (input in inputs) appendLine("uniform ${input.type} ${input.name};")
            for (shape in VolumeShape.entries) appendLine("#define HE_${shape.name} ${shape.ordinal}")
            if (mesh) {
                appendLine(extent)
                appendLine(shaderSource("volumetric/mesh_field.glsl"))
                appendLine("#define HE_MESH_GEOMETRY")
            }
            appendLine(grid)
            appendLine(shaderSource("volumetric/shape.glsl"))
            appendLine(shaderSource("lighting/local_lights.glsl"))
            appendLine(code.volumeFunction())
            appendLine(shaderSource("volumetric/scatter.glsl"))
        }
        val layers = if (!mesh) LAYERS else buildString {
            appendLine("#version 330 core")
            appendLine("uniform ${field.type} ${field.name};")
            appendLine(grid)
            appendLine(extent)
            appendLine(shaderSource("volumetric/mesh_slices.gsh"))
        }
        program = VolumeProgram(glsl, layers)
        try {
            val testDepth = program[depth.name] >= 0
            val resources = buildList<ShaderResource> {
                if (testDepth) add(depth)
                addAll(materialInputs)
                add(bindings)
                if (program["he_LightCount"] >= 0) addAll(LocalLightInputs.resources)
                if (mesh) {
                    add(field)
                    if (program[vertices.name] >= 0) add(vertices)
                }
            }
            linked = ShaderBindings.resolve(program.id, resources)
            depthUnit = if (testDepth) linked.textureUnit(depth) else -1
            updates = linked.updates(resources)
            writer = bindings.link(linked)
        } catch (failure: Throwable) {
            program.close()
            throw failure
        }
    }

    fun draw(
        frame: SceneLightFrame, grid: FroxelGrid, part: VolumePart, mesh: VolumeMeshField?,
        ambient: Vector3f, crop: FroxelBounds?, limits: Int,
    ) {
        program.use()
        updates?.run()
        if (!noiseUploaded) {
            glUniform4uiv(program["he_BlueRanks[0]"], VolumeSampling.ranks)
            noiseUploaded = true
        }
        program.vector("he_JitterPhase", grid.jitter)
        if (grid.jitter.w > 0f) program.matrix("he_PreviousClip", grid.previousClip)
        if (depthUnit >= 0) {
            glActiveTexture(GL_TEXTURE0 + depthUnit)
            glBindSampler(depthUnit, 0)
            glBindTexture(GL_TEXTURE_2D, limits)
            glUniform1i(program["he_TestDepth"], if (limits != 0) 1 else 0)
        }
        val eye = frame.eye
        glUniform3f(program["he_Eye"], eye.x().toFloat(), eye.y().toFloat(), eye.z().toFloat())
        glUniform3f(program["he_Ambient"], ambient.x, ambient.y, ambient.z)
        val skyDirection = program["he_SkyDirection"]
        if (skyDirection >= 0) {
            val sky = frame.sky
            val light = if (sky == null) Vector3f(-0.45f, 0.85f, 0.25f)
            else Vector3f(sky.sunX, sky.sunY, 0f).also {
                if (sky.sunY < 0f) it.negate()
                it.y += 0.35f
            }
            frame.viewMatrix.transformDirection(light).normalize()
            glUniform3f(skyDirection, light.x, light.y, light.z)
        }
        glUniform2f(program["he_Viewport"], grid.x.toFloat(), grid.y.toFloat())
        glUniform1f(program["he_Shell"], part.shell)
        glUniform1i(program["he_Beam"], part.beam)
        glUniform1i(program["he_Shape"], part.shape.ordinal)
        glUniform3f(program["he_AxisScale"], part.scale.x, part.scale.y, part.scale.z)
        program.vector("he_Z", grid.params)
        program.vector("he_Parameters", part.parameters)
        program.vector("he_FrameUV", part.uvWindow)
        program.vector("he_Path", part.path)
        part.ribbonV?.let { glUniform2f(program["he_RibbonV"], it.x, it.y) }
        program.vector("he_Start", part.startColor)
        program.vector("he_End", part.endColor)
        program.matrix("he_RayMatrix", grid.viewRay)
        if (mesh != null) {
            program.matrix("he_Projection", grid.projection)
            glUniform2f(program["he_AxialScale"], 1f / grid.maxRayScale, grid.depthScale)
        }
        program.matrix("he_Local", part.inverse)
        program.matrix("he_ToView", part.matrix)
        MemoryStack.stackPush().use { stack ->
            glUniformMatrix3fv(program["he_ViewToWorld"], false, frame.viewToWorld.get(stack.mallocFloat(9)))
        }
        try {
            mesh?.bind(program.id, linked.textureUnit(field),
                if (program[vertices.name] >= 0) linked.textureUnit(vertices) else -1)
            writer.scoped {
                writer.write(part.material)
                for ((unit, texture) in textures) {
                    glActiveTexture(GL_TEXTURE0 + unit)
                    glBindTexture(GL_TEXTURE_2D, texture)
                }
                program.slices(grid, part.bounds, crop)
            }
        } finally {
            mesh?.unbind()
        }
    }

    override fun close() = program.close()
}

internal object VolumePrograms {
    private val programs = mutableMapOf<Pair<String, Boolean>, VolumeInjection?>()
    private val builtin = mutableMapOf<String, VolumeProgram>()
    var revision = 0L
        private set
    private var computeUnavailable = false
    private var array = 0

    init {
        ShaderGraphsChangedEvent.register { event ->
            val paths = event.paths
            if (paths == null) {
                clear()
                return@register
            }
            revision++
            VolumeMeshFields.invalidate(paths)
            programs.entries.removeIf { (key, value) ->
                if (key.first !in paths) false else {
                    value?.close()
                    true
                }
            }
        }
    }

    fun fullscreen() {
        if (array == 0) array = glGenVertexArrays()
        glBindVertexArray(array)
    }

    fun material(part: VolumePart): VolumeInjection? {
        val name = part.material.surface.graph
        val field = part.field != null
        val key = name to field
        if (key !in programs) {
            programs[key] = try {
                ShaderMaterials.inspectVolume(name)?.let {
                    VolumeInjection(it, field, ShaderMaterials.read(name)?.volumeSelfShadow == true)
                }
            } catch (failure: Exception) {
                ShaderMaterials.warn(name, failure.message ?: "Cannot compile volume graph")
                null
            }
        }
        return programs[key]
    }

    fun builtin(name: String, create: () -> VolumeProgram) = builtin.getOrPut(name, create)

    /** A 3.3 context can still expose all compute and image operations through ARB. */
    fun columns(): VolumeProgram? {
        if (computeUnavailable) return null
        builtin["columns"]?.let { return it }
        val caps = GL.getCapabilities()
        val preamble = when {
            caps.OpenGL43 -> "#version 430 core"
            caps.GL_ARB_compute_shader && caps.GL_ARB_shader_image_load_store &&
                caps.GL_ARB_shader_image_size && caps.GL_ARB_shading_language_420pack -> """
                    #version 330 core
                    #extension GL_ARB_compute_shader : require
                    #extension GL_ARB_shader_image_load_store : require
                    #extension GL_ARB_shader_image_size : require
                    #extension GL_ARB_shading_language_420pack : require
                """.trimIndent()
            else -> {
                computeUnavailable = true
                return null
            }
        }
        return try {
            builtin("columns") {
                val source = preamble + "\n#define HE_COMPUTE\n" + shaderSource("volumetric/integrate.glsl")
                VolumeProgram(source, compute = true)
            }
        } catch (failure: Exception) {
            computeUnavailable = true
            HollowEngine.LOGGER.warn("Could not compile volume integration, using the raster pass", failure)
            null
        }
    }

    fun clear() {
        revision++
        programs.values.forEach { it?.close() }
        programs.clear()
        builtin.values.forEach { it.close() }
        builtin.clear()
        computeUnavailable = false
        if (array != 0) glDeleteVertexArrays(array)
        array = 0
        VolumeMeshFields.clear()
    }
}
