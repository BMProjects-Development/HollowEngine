package ru.hollowhorizon.hollowengine.client.shadergraph

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.lwjgl.glfw.GLFW.*
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL32.*
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertNotEquals

/** Opt in on machines with an OpenGL driver. Exercise actual shader linkage and a nested graph draw. */
@EnabledIfEnvironmentVariable(named = "HOLLOWENGINE_GL_TEST", matches = "1")
class GraphDriverTest {
    private val width = 384
    private val height = 144

    private fun resource(path: String) = requireNotNull(javaClass.getResource("/assets/$path")) { path }.readText()

    private fun link(vertex: String, fragment: String): Int {
        val program = glCreateProgram()
        fun attach(type: Int, code: String) {
            val shader = glCreateShader(type)
            val source = Regex("(?m)^#moj_import <(.*)>").replace(code) {
                resource("minecraft/shaders/include/" + it.groupValues[1]).lineSequence()
                    .filterNot { line -> line.startsWith("#version") }.joinToString("\n")
            }
            glShaderSource(shader, source)
            glCompileShader(shader)
            check(glGetShaderi(shader, GL_COMPILE_STATUS) != 0) { glGetShaderInfoLog(shader) + "\n" + source }
            glAttachShader(program, shader)
            glDeleteShader(shader)
        }
        attach(GL_VERTEX_SHADER, vertex)
        attach(GL_FRAGMENT_SHADER, fragment)
        glLinkProgram(program)
        check(glGetProgrami(program, GL_LINK_STATUS) != 0) { glGetProgramInfoLog(program) }
        return program
    }

    @Test
    fun renderNestedGraph() {
        check(glfwInit())
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE)
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3)
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 2)
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE)
        val window = glfwCreateWindow(width, height, "Material test", 0L, 0L)
        check(window != 0L)
        try {
            glfwMakeContextCurrent(window)
            GL.createCapabilities()
            val root = "hollowengine/shaders/graph/"
            for (file in listOf("waves.slang", "pulse.shadergraph")) {
                ShaderMaterials.slangChanged("hollowengine:shaders/graph/$file", resource(root + file))
            }
            val graph = ShaderGraphFormat.readMaterial(resource("hollowengine/materials/examples/pulse_waves.material"))
            val code = ShaderGraphCompiler.compile(graph)
            for (template in listOf(ShaderGraphTemplates.MESH, ShaderGraphTemplates.PARTICLE, ShaderGraphTemplates.RIBBON)) {
                val pair = ShaderGraphTemplates.surface(code, template)
                glDeleteProgram(link(pair.vertex, pair.fragment))
            }
            val named = ShaderGraphCompiler.compile(graph
                .withNode(ShaderGraphNode("constant", ShaderNodeLibrary.SLANG_CONSTANT, options = mapOf("name" to "tint")))
                .withNode(ShaderGraphNode("other", ShaderNodeLibrary.SLANG_CONSTANT, options = mapOf("name" to "unused")))
                .withLink("constant", "Out", "surface", SurfaceOutputs.COLOR))
            val pair = ShaderGraphTemplates.surface(named, ShaderGraphTemplates.MESH)
            val namedProgram = link(pair.vertex, pair.fragment)
            checkNotNull(GraphConstantBuffer.create(namedProgram, named.constants)).use {
                it.bind()
                it.restore()
            }
            glDeleteProgram(namedProgram)
            val post = ShaderGraphFormat.readMaterial(resource("hollowengine/materials/post/depth_fog.material"))
            val effect = ShaderGraphTemplates.post(ShaderGraphCompiler.compile(post))
            glDeleteProgram(link(effect.vertex, effect.fragment))
            val screen = ShaderGraphCompiler.compilePreview(post)
            glDeleteProgram(link(ShaderGraphTemplates.previewVertex(screen), ShaderGraphTemplates.preview(screen)))
            val preview = ShaderGraphCompiler.compilePreview(graph)
            val program = link(ShaderGraphTemplates.previewVertex(preview), ShaderGraphTemplates.preview(preview))
            glUseProgram(program)
            fun location(name: String) = glGetUniformLocation(program, name)
            glUniform1i(location("PreviewNode"), preview.previewIndex.getValue("surface"))
            glUniform1f(location("PreviewFlat"), 1f)
            glUniform1f(location(propertyUniform("speed")), 1.5f)
            glUniform2f(location("PreviewSize"), width.toFloat(), height.toFloat())
            val identity = FloatArray(16) { if (it % 5 == 0) 1f else 0f }
            for (name in listOf("ModelViewMat", "ProjMat", "PreviewModel")) {
                glUniformMatrix4fv(location(name), false, identity)
            }
            val values = preview.values.flatMap { slot ->
                val node = requireNotNull(graph.node(slot.node))
                val pin = requireNotNull(ShaderNodeTypes.of(node.type)).codeInputs(node).first { it.name == slot.pin }
                val data = node.values[slot.pin] ?: pin.default
                List(4) { data.getOrNull(it) ?: data.lastOrNull() ?: 0f }
            }
            if (values.isNotEmpty()) glUniform4fv(location("PreviewValues"), values.toFloatArray())
            glBindVertexArray(glGenVertexArrays())
            fun attribute(name: String, data: FloatArray) {
                val index = glGetAttribLocation(program, name)
                if (index < 0) return
                glBindBuffer(GL_ARRAY_BUFFER, glGenBuffers())
                glBufferData(GL_ARRAY_BUFFER, data, GL_STATIC_DRAW)
                glVertexAttribPointer(index, 2, GL_FLOAT, false, 0, 0L)
                glEnableVertexAttribArray(index)
            }
            attribute("Position", floatArrayOf(-1f, -1f, 3f, -1f, -1f, 3f))
            attribute("UV0", floatArrayOf(0f, 0f, 2f, 0f, 0f, 2f))
            val pixels = ByteBuffer.allocateDirect(width * height * 3)
            val bytes = ByteArray(pixels.capacity())
            val checksums = mutableSetOf<Int>()
            repeat(3) { frame ->
                glUniform1f(location("PreviewTime"), frame * 0.5f)
                glDrawArrays(GL_TRIANGLES, 0, 3)
                glReadPixels(0, 0, width, height, GL_RGB, GL_UNSIGNED_BYTE, pixels)
                pixels.get(0, bytes)
                checksums += bytes.contentHashCode()
            }
            check(glGetError() == GL_NO_ERROR)
            assertNotEquals(1, checksums.size)
            glDeleteProgram(program)
        } finally {
            ShaderMaterials.clear()
            glfwDestroyWindow(window)
            glfwTerminate()
        }
    }
}
