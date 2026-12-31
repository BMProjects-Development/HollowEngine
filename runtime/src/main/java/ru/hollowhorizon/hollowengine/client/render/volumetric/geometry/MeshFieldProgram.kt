package ru.hollowhorizon.hollowengine.client.render.volumetric.geometry

import com.mojang.blaze3d.systems.RenderSystem
import org.joml.Matrix4fc
import org.joml.Vector4f
import org.joml.Vector4fc
import org.lwjgl.opengl.GL33.*
import org.lwjgl.system.MemoryStack
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.*
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.*
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr.vertexOffsetModule
import ru.hollowhorizon.hollowengine.client.shadergraph.ModelProperties
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGlslVersions
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraph
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraphCompiler
import ru.hollowhorizon.hollowengine.client.shadergraph.SurfaceOutputs

internal fun meshShader(name: String) = shaderSource("volumetric/mesh_$name")

internal fun meshProgram(link: (Int) -> Unit): Int {
    val program = glCreateProgram()
    check(program != 0) { "Could not create volume mesh program" }
    try {
        link(program)
        glLinkProgram(program)
        requireLinkedProgram(program)
        return program
    } catch (failure: Throwable) {
        glDeleteProgram(program)
        throw failure
    }
}

internal const val LAYERS_PER_BATCH = 32

internal class MeshFieldProgram(name: String, layered: Boolean = false) : AutoCloseable {
    private val id = meshProgram { program ->
        val header = buildString {
            appendLine("#version 330 core")
            appendLine("#define LAYERS_PER_BATCH $LAYERS_PER_BATCH")
            appendLine("#define VERTICES_PER_BATCH ${4 * LAYERS_PER_BATCH}")
            appendLine(meshShader("grid.glsl"))
        }
        val weights = if (name == "seed") "#define HE_MESH_FIELD_BUILD\n" + meshShader("field.glsl") + "\n" else ""
        LinkedShaderPatches.compileStage(program, GL_VERTEX_SHADER, header + meshShader("$name.vsh"))
        if (layered) LinkedShaderPatches.compileStage(program, GL_GEOMETRY_SHADER, header + meshShader("$name.gsh"))
        LinkedShaderPatches.compileStage(program, GL_FRAGMENT_SHADER, header + weights + meshShader("$name.fsh"))
    }
    private val grid = glGetUniformLocation(id, "grid")
    private val padding = glGetUniformLocation(id, "padding")
    private val vertices = glGetUniformLocation(id, "vertices")
    private val seeds = glGetUniformLocation(id, "seeds")
    private val parity = glGetUniformLocation(id, "parity")
    private val step = glGetUniformLocation(id, "jump")

    fun use(size: FieldGrid, shell: Float = 0f) {
        glUseProgram(id)
        glUniform3i(grid, size.x, size.y, size.z)
        glUniform1f(padding, shell)
        glUniform1i(vertices, 1)
        glUniform1i(seeds, 1)
        glUniform1i(parity, 2)
    }

    fun jump(distance: Int) = glUniform1i(step, distance)
    override fun close() = glDeleteProgram(id)
}

/** The mesh VAO already exposes the result of skinning and morphing. Capture in index order. */
internal class MeshCapture private constructor(
    private val id: Int,
    private val writer: MaterialWriter?,
    private val update: Runnable?,
) : AutoCloseable {
    private val transform = glGetUniformLocation(id, "modelView")
    private val normals = glGetUniformLocation(id, "normalMatrix")
    private val hasUV = glGetUniformLocation(id, "hasUV")
    private val window = glGetUniformLocation(id, "uvWindow")

    fun draw(
        field: VolumeMeshField, primitive: Primitive, pose: MeshPose?, part: StaticPart?, slot: StaticSlot?,
        material: PbrMaterial?, modelView: Matrix4fc?, uvWindow: Vector4fc?,
    ) {
        if (pose != null) primitive.standaloneRenderer().deform(pose)
        val geometry = part?.geometry ?: primitive.standaloneRenderer()
        glBindVertexArray(geometry.fixedVao())
        glUseProgram(id)
        glUniform1i(hasUV, glGetVertexAttribi(2, GL_VERTEX_ATTRIB_ARRAY_ENABLED))
        fun capture() {
            glEnable(GL_RASTERIZER_DISCARD)
            glBindBufferBase(GL_TRANSFORM_FEEDBACK_BUFFER, 0, field.buffer)
            glBeginTransformFeedback(GL_POINTS)
            if (geometry is StaticGeometry || primitive.indices != null) {
                val offset = (slot?.firstIndex ?: 0) * Int.SIZE_BYTES.toLong()
                glDrawElements(GL_POINTS, field.vertexCount, GL_UNSIGNED_INT, offset)
            } else glDrawArrays(GL_POINTS, 0, field.vertexCount)
            glEndTransformFeedback()
            glBindBufferBase(GL_TRANSFORM_FEEDBACK_BUFFER, 0, 0)
            glDisable(GL_RASTERIZER_DISCARD)
        }
        if (writer == null) return capture()
        checkNotNull(modelView)
        if (uvWindow == null) glUniform4f(window, 0f, 0f, 1f, 1f)
        else glUniform4f(window, uvWindow.x(), uvWindow.y(), uvWindow.z(), uvWindow.w())
        MemoryStack.stackPush().use { stack ->
            glUniformMatrix4fv(transform, false, modelView.get(stack.mallocFloat(16)))
            glUniformMatrix3fv(normals, false, normalMatrixOf(modelView).get(stack.mallocFloat(9)))
        }
        update?.run()
        writer.scoped {
            writer.write(checkNotNull(material))
            capture()
        }
    }

    override fun close() = glDeleteProgram(id)

    companion object {
        fun create(graph: ShaderGraph?): MeshCapture {
            val code = graph?.let {
                ShaderGraphCompiler.compile(it, requested = setOf(SurfaceOutputs.VERTEX_OFFSET),
                    linearColor = true, glsl = ShaderGlslVersions(vertex = 330))
            }
            if (code != null) require(code.diagnostics.isEmpty()) { code.diagnostics.joinToString() }
            val bindings = MaterialBindings()
            if (code != null) {
                bindings.properties(code)
                bindings.sampler("Sampler0", ModelProperties.ALBEDO)
                bindings.uniform<Vector4f>("tint") { location, material ->
                    val color = material.color
                    glUniform4f(location, color.r, color.g, color.b, color.a)
                }
                bindings.sharedUniform<Boolean>("orthographic") { location ->
                    val p = RenderSystem.getProjectionMatrix()
                    glUniform1i(location, if (p.m03() == 0f && p.m13() == 0f && p.m23() == 0f) 1 else 0)
                }
            }
            val inputs = bindings.standaloneInputs()
            val source = buildString {
                appendLine("#version 330 core")
                if (code != null) {
                    appendLine("#define HE_VERTEX_OFFSET")
                    for (input in inputs) appendLine("uniform ${input.type} ${input.name};")
                    appendLine("uniform mat4 modelView; uniform mat3 normalMatrix;")
                    appendLine("uniform vec4 uvWindow;")
                    appendLine("vec2 sg_frame_uv(vec2 uv) { return uvWindow.xy + uv * uvWindow.zw; }")
                    val view = "orthographic || dot(sg_position, sg_position) < 1e-10 ? vec3(0,0,1) : normalize(-sg_position)"
                    appendLine(code.vertexOffsetModule(true, view))
                }
                appendLine(meshShader("capture.vsh"))
            }
            val program = meshProgram {
                LinkedShaderPatches.compileStage(it, GL_VERTEX_SHADER, source)
                glTransformFeedbackVaryings(it, arrayOf<CharSequence>("positionU", "normalV"), GL_INTERLEAVED_ATTRIBS)
            }
            if (code == null) return MeshCapture(program, null, null)
            try {
                val resources = inputs.toList() + bindings
                val linked = ShaderBindings.resolve(program, resources)
                return MeshCapture(program, bindings.link(linked), linked.updates(resources))
            } catch (failure: Throwable) {
                glDeleteProgram(program)
                throw failure
            }
        }
    }
}
