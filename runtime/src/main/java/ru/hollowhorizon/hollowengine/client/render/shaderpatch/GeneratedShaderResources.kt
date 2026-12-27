package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import com.mojang.blaze3d.shaders.Program
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.renderer.ShaderInstance
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.PackResources
import net.minecraft.server.packs.resources.Resource
import net.minecraft.server.packs.resources.ResourceProvider
import org.lwjgl.opengl.GL20.glDeleteProgram
import org.lwjgl.opengl.GL20.glDeleteShader
import org.lwjgl.opengl.GL20.glGetUniformLocation
import ru.hollowhorizon.hollowengine.bridge.client.GeneratedShaderBuild
import ru.hollowhorizon.hollowengine.bridge.mixins.client.ShaderInstanceAccessor
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.util.Optional

/** Serve a generated core program and resolve its external imports through the current resource packs. */
internal class GeneratedShaderResources(
    private val resources: ResourceProvider,
    private val pack: PackResources,
    private val name: String,
    json: String,
    stages: Map<String, String>,
) {
    private val files = buildMap {
        put("shaders/core/$name.json", json)
        stages.forEach { (extension, source) -> put("shaders/core/$name.$extension", source) }
    }

    fun build(format: VertexFormat): ShaderInstance {
        val build = Build()
        return try {
            ShaderInstance(build, name, format)
        } catch (failure: Throwable) {
            build.abort(failure)
            throw failure
        }
    }

    /** A failed ShaderInstance constructor can leave uniforms and stages without an owner. */
    private inner class Build : ResourceProvider, GeneratedShaderBuild {
        private var instance: ShaderInstance? = null
        private val stages = mutableListOf<() -> Unit>()

        override fun getResource(location: ResourceLocation): Optional<Resource> {
            val text = files[location.path].takeIf { location.namespace == ResourceLocation.DEFAULT_NAMESPACE }
            if (text != null) return Optional.of(Resource(pack) { StageStream(ByteArrayInputStream(text.toByteArray())) })
            val external = resources.getResource(location)
            if (Program.Type.entries.none { location.path.endsWith(it.extension) }) return external
            return external.map { resource ->
                Resource(resource.source(), { StageStream(resource.open()) }, resource::metadata)
            }
        }

        override fun onConstruct(shader: ShaderInstance) {
            instance = shader
        }

        /** The host descriptor includes inputs optimized out of this variant, including across stages. */
        override fun onLinked(shader: ShaderInstance) {
            val program = shader.id
            requireLinkedProgram(program)
            val host = shader as ShaderInstanceAccessor
            host.samplerNames().removeIf { glGetUniformLocation(program, it) < 0 }
            val uniforms = host.uniforms().iterator()
            while (uniforms.hasNext()) {
                val uniform = uniforms.next()
                if (glGetUniformLocation(program, uniform.name) >= 0) continue
                uniforms.remove()
                uniform.close()
            }
        }

        private inner class StageStream(stream: InputStream) : FilterInputStream(stream), GeneratedShaderBuild.StageInput {
            override fun onStageCreated(type: Program.Type, name: String, shader: Int) {
                stages += { type.programs[name]?.close() ?: glDeleteShader(shader) }
            }
        }

        fun abort(failure: Throwable) {
            instance?.let { shader ->
                if (shader.id != 0) failure.cleanup { glDeleteProgram(shader.id) }
                for (uniform in (shader as ShaderInstanceAccessor).uniforms()) failure.cleanup(uniform::close)
            }
            stages.forEach { failure.cleanup(it) }
        }
    }

    private inline fun Throwable.cleanup(dispose: () -> Unit) {
        try {
            dispose()
        } catch (cleanup: Throwable) {
            if (cleanup !== this) addSuppressed(cleanup)
        }
    }
}
