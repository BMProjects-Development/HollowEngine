package ru.hollowhorizon.hollowengine.client.shadergraph

/** The two stages of a compiled graph, ready for a shader program. */
class ShaderGraphSources(val vertex: String, val fragment: String)

/**
 * A shader a graph is compiled into: GLSL of the engine with marked places where the graph's code
 * goes, and the engine inputs it defines for the graph.
 */
class ShaderGraphTemplate(
    val name: String,
    private val vertexPath: String?,
    private val fragmentPath: String,
    val available: Set<ShaderInput>,
) {
    val vertexSource: String? by lazy { vertexPath?.let(::readTemplate) }
    val fragmentSource: String by lazy { readTemplate(fragmentPath) }
}

/**
 * The templates the engine has, and how a compiled graph is put into one.
 *
 * Markers in a template: `//#uniforms` for the properties, `//#functions` for what the nodes share,
 * `//#vertex` and `//#fragment` for each stage's code with the output node's inputs written to
 * `sg_out_*`. The preview fragment host is compiled directly from Slang.
 */
object ShaderGraphTemplates {
    private const val ROOT = "/assets/hollowengine/shaders/graph/"

    /** Particle quads, drawn with the instance attributes of the engine particle program. */
    val PARTICLE = ShaderGraphTemplate(
        name = "particle",
        vertexPath = ROOT + "particle.vsh",
        fragmentPath = ROOT + "particle.fsh",
        available = ShaderTarget.SURFACE.inputs,
    )

    /** The built-in meshes, drawn with the instance attributes of the engine mesh program. */
    val MESH = ShaderGraphTemplate(
        name = "mesh",
        vertexPath = ROOT + "mesh.vsh",
        fragmentPath = ROOT + "surface.fsh",
        available = ShaderTarget.SURFACE.inputs,
    )

    /** Trails and beams, built on the CPU in the vanilla particle format. */
    val RIBBON = ShaderGraphTemplate(
        name = "ribbon",
        vertexPath = ROOT + "ribbon.vsh",
        fragmentPath = ROOT + "surface.fsh",
        available = ShaderTarget.SURFACE.inputs,
    )

    /** Post effects: a quad over the whole frame, reading the frame and its depth. */
    val POST = ShaderGraphTemplate(
        name = "post",
        vertexPath = ROOT + "post.vsh",
        fragmentPath = ROOT + "post.fsh",
        available = ShaderTarget.POST.inputs,
    )

    internal val filterMaskFragment by lazy {
        readTemplate(ROOT + "filter_mask.fsh")
    }

    internal val previewHost by lazy { readTemplate(ROOT + "preview.slangh") }

    /** The previews of the editor: a quad over a small target per node. */
    val PREVIEW = ShaderGraphTemplate(
        name = "preview",
        vertexPath = ROOT + "preview.vsh",
        fragmentPath = ROOT + "preview.fsh",
        available = ShaderInput.entries.toSet(),
    )

    /** Compile only the graph stages. The engine's fixed post quad never depends on graph code. */
    fun surface(code: ShaderGraphCode, template: ShaderGraphTemplate): ShaderGraphSources {
        val moved = SurfaceOutputs.VERTEX_OFFSET in code.linkedOutputs
        val vertex = SlangStage(
            code.vertex, true, code.properties, code.vertexLibraries, template.available,
            if (moved) mapOf("sg_out_vertex_offset" to ShaderType.VEC3) else emptyMap(),
            if (moved) "heWrite_sg_out_vertex_offset(${code.outputs.getValue(SurfaceOutputs.VERTEX_OFFSET)});" else "",
            code.constants,
        )
        val emission = SurfaceOutputs.EMISSION in code.linkedOutputs
        val outputs = linkedMapOf(
            "sg_out_color" to ShaderType.VEC3,
            "sg_out_alpha" to ShaderType.FLOAT,
            "sg_out_alpha_clip" to ShaderType.FLOAT,
        )
        if (emission) outputs["sg_out_emission"] = ShaderType.VEC3
        val body = buildString {
            appendLine("heWrite_sg_out_color(${code.outputs.getValue(SurfaceOutputs.COLOR)});")
            appendLine("heWrite_sg_out_alpha(${code.outputs.getValue(SurfaceOutputs.ALPHA)});")
            appendLine("heWrite_sg_out_alpha_clip(${code.outputs.getValue(SurfaceOutputs.ALPHA_CLIP)});")
            if (emission) appendLine("heWrite_sg_out_emission(${code.outputs.getValue(SurfaceOutputs.EMISSION)});")
        }
        val fragment = SlangStage(code.fragment, false, code.properties, code.fragmentLibraries, template.available, outputs, body, code.constants)
        return ShaderGraphSources(
            vertex = vertex.fill(requireNotNull(template.vertexSource), "//#vertex"),
            fragment = fragment.fill(template.fragmentSource, "//#fragment")
                .replace("bool sg_has_emission = false;", "bool sg_has_emission = $emission;"),
        )
    }

    fun post(code: ShaderGraphCode): ShaderGraphSources {
        val fragment = SlangStage(
            code.fragment, false, code.properties, code.fragmentLibraries, code.inputs + ShaderInput.UV,
            mapOf("sg_out_color" to ShaderType.VEC3, "sg_out_alpha" to ShaderType.FLOAT),
            """
                heWrite_sg_out_color(${code.outputs.getValue(PostOutputs.COLOR)});
                heWrite_sg_out_alpha(${code.outputs.getValue(PostOutputs.ALPHA)});
            """.trimIndent(),
            code.constants,
        )
        return ShaderGraphSources(
            vertex = requireNotNull(POST.vertexSource),
            fragment = fragment.fill(postTemplate(POST.fragmentSource, code.inputs), "//#fragment"),
        )
    }

    fun preview(code: ShaderPreviewCode): String = SlangStage(
        code.statements, false, code.properties, code.libraries, PREVIEW.available,
        mapOf("fragColor" to ShaderType.VEC4), code.selection, code.constants, preview = code.target,
    ).previewFragment(PREVIEW.fragmentSource, previewValues(code))

    fun previewVertex(code: ShaderPreviewCode): String = SlangStage(
        code.vertex, true, code.properties, code.vertexLibraries, ShaderTarget.SURFACE.inputs,
        if (code.displaced.isEmpty()) emptyMap() else mapOf("sg_out_vertex_offset" to ShaderType.VEC3),
        code.vertexSelection, code.constants, preview = code.target,
    ).fill(requireNotNull(PREVIEW.vertexSource), "//#vertex", previewValues(code))

    private fun previewValues(code: ShaderPreviewCode): String =
        if (code.values.isEmpty()) "" else "uniform vec4 PreviewValues[${code.values.size}];"
}

private fun readTemplate(path: String): String =
    ShaderGraphTemplates::class.java.getResourceAsStream(path)?.use { it.reader().readText() }
        ?: error("The shader graph template is missing: $path")
