package ru.hollowhorizon.hollowengine.client.render.lighting.shadow.terrain

import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.texture.TextureAtlas
import org.lwjgl.opengl.GL33.*
import org.lwjgl.system.MemoryStack
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.ShadowFace
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.LinkedShaderPatches
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.requireLinkedProgram
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.shaderSource

internal class TerrainDepthProgram private constructor(val id: Int) : AutoCloseable {
    private val projection = location("he_DepthMatrix")
    private val offset = location("u_RegionOffset")
    private val cutout = location("he_Cutout")
    private val texture = location("he_BlockAtlas")
    private val shrink = glGetUniformLocation(id, "u_TexCoordShrink")
    private var atlas = 0

    fun location(name: String): Int =
        glGetUniformLocation(id, name).also { require(it >= 0) { "Missing terrain depth uniform $name" } }

    fun begin(face: ShadowFace, subTexelBits: Int = 0) {
        glUseProgram(id)
        MemoryStack.stackPush().use { stack ->
            glUniformMatrix4fv(projection, false, face.matrix.get(stack.mallocFloat(16)))
        }
        val blocks = Minecraft.getInstance().textureManager.getTexture(TextureAtlas.LOCATION_BLOCKS).id
        glBindTexture(GL_TEXTURE_2D, blocks)
        if (atlas != blocks) {
            glUniform1i(texture, 0)
            if (shrink >= 0) {
                val subTexels = (1 shl subTexelBits).toFloat()
                fun bias(dimension: Int) = 1f / 32768f - 1f / (glGetTexLevelParameteri(GL_TEXTURE_2D, 0, dimension) * subTexels)
                glUniform2f(shrink, bias(GL_TEXTURE_WIDTH), bias(GL_TEXTURE_HEIGHT))
            }
            atlas = blocks
        }
    }

    fun offset(face: ShadowFace, x: Int, y: Int, z: Int) {
        val origin = face.origin
        glUniform3f(offset, (x - origin.x).toFloat(), (y - origin.y).toFloat(), (z - origin.z).toFloat())
    }

    fun cutout(enabled: Boolean) = glUniform1i(cutout, if (enabled) 1 else 0)

    override fun close() = glDeleteProgram(id)

    companion object {
        fun build(vertex: String, attributes: Map<String, Int>): TerrainDepthProgram {
            val program = glCreateProgram()
            check(program != 0) { "Could not create terrain depth program" }
            try {
                LinkedShaderPatches.compileStage(program, GL_VERTEX_SHADER, vertex)
                LinkedShaderPatches.compileStage(program, GL_FRAGMENT_SHADER, shaderSource("lighting/shadow/terrain.fsh"))
                attributes.forEach { (name, index) -> glBindAttribLocation(program, index, name) }
                glLinkProgram(program)
                requireLinkedProgram(program)
                return TerrainDepthProgram(program)
            } catch (failure: Throwable) {
                glDeleteProgram(program)
                throw failure
            }
        }
    }
}
