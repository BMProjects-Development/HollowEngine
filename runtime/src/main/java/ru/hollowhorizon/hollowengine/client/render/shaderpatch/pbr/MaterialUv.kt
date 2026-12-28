package ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr

import org.joml.Vector4f
import org.lwjgl.opengl.GL33.glUniform4f
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.MaterialBindings
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderBackend
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderInput
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraphCode
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderInput as GraphInput

internal const val FRAME_UNIFORM = "he_UvWindow"
internal const val FRAME_FUNCTION = "he_MaterialWindow"

/** Keep the original mesh coordinates for graph nodes, even for flipped and zero-width atlas frames. */
internal class MaterialUv(code: ShaderGraphCode) {
    private val frame = GraphInput.FRAME_UV in code.inputs
    val enabled = frame || GraphInput.UV in code.inputs

    fun register(bindings: MaterialBindings): Set<ShaderInput> {
        if (!enabled) return emptySet()
        return bindings.expression {
            uniform<Vector4f>(FRAME_UNIFORM) { location, _ -> glUniform4f(location, 0f, 0f, 1f, 1f) }
        }
    }

    fun install(vertex: GlslStage, fragment: GlslStage, backend: ShaderBackend) {
        if (!enabled) return
        val main = vertex.function("main", emptyList())
        vertex.declare("""
            vec4 $FRAME_FUNCTION() { return $FRAME_UNIFORM; }
            vec2 sg_frame_uv(vec2 uv) {
                vec4 rect = $FRAME_FUNCTION();
                return rect.xy + uv * rect.zw;
            }
        """.trimIndent())
        val raw = if (backend == ShaderBackend.IRIS) {
            vertex.replaceReferences("gl_MultiTexCoord0", "he_FramedTexCoord()")
            vertex.declare("vec4 he_FramedTexCoord() { return vec4(sg_frame_uv(gl_MultiTexCoord0.xy), gl_MultiTexCoord0.zw); }")
            "gl_MultiTexCoord0.xy"
        } else {
            main.replaceReferences("UV0", "sg_frame_uv(UV0)")
            "UV0"
        }
        fun varying(type: String, name: String, value: String) {
            val output = if (vertex.version < 130) "varying" else "out"
            val input = if (fragment.version < 130) "varying" else "in"
            vertex.declare("$output $type $name;")
            fragment.declare("$input $type $name;")
            main.prepend("$name = $value;")
        }
        varying("vec2", "he_SurfaceUV", raw)
        if (frame) {
            varying("vec4", "he_SurfaceFrame", "$FRAME_FUNCTION()")
            fragment.declare("vec2 sg_frame_uv(vec2 uv) { return he_SurfaceFrame.xy + uv * he_SurfaceFrame.zw; }")
        }
    }

    val localInput get() = if (enabled) "he_SurfaceUV" else "sg_texture_uv"
}
