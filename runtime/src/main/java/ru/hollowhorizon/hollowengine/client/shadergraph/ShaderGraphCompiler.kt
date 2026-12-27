package ru.hollowhorizon.hollowengine.client.shadergraph

/** What can be wrong with a graph, for the editor to point at. */
enum class ShaderProblem {
    UNKNOWN_NODE,
    UNKNOWN_PIN,
    MISSING_NODE,
    NO_OUTPUT_NODE,
    SECOND_OUTPUT_NODE,
    CYCLE,
    TYPE_MISMATCH,
    UNRESOLVED_TYPE,
    FRAGMENT_ONLY_IN_VERTEX,
    UNAVAILABLE_INPUT,
    INVALID_EXPRESSION,
    GLSL_ERROR,
    MISSING_FIELD,
    DUPLICATE_FIELD,
    MISSING_FUNCTION,
    FUNCTION_CYCLE,
    INVALID_SIGNATURE,
}

/** A problem, the node it is on, what it is about, and for some problems which of their kinds it is. */
data class ShaderDiagnostic(
    val problem: ShaderProblem,
    val node: String? = null,
    val detail: String = "",
    val reason: String? = null,
)

/** The GLSL of one stage: statements in order, each declaring the variables of one node's outputs. */
class ShaderStageCode(val statements: List<String>) {
    val text: String get() = statements.joinToString("\n")
}

/**
 * A graph compiled for one place it runs: the code of each stage, what each input of the output node
 * is, and everything the shader around it has to declare.
 */
class ShaderGraphCode(
    /** The shared functions each stage calls; a fragment-only one, such as a derivative, never goes in the vertex stage. */
    val vertexLibraries: List<ShaderLibrary>,
    val fragmentLibraries: List<ShaderLibrary>,
    val properties: List<ShaderGraphProperty>,
    val vertex: ShaderStageCode,
    val fragment: ShaderStageCode,
    val outputs: Map<String, String>,
    val linkedOutputs: Set<String>,
    val inputs: Set<ShaderInput>,
    val diagnostics: List<ShaderDiagnostic>,
    val types: ShaderGraphTypes,
    val shading: String? = null,
    /** Authored BSDF inputs, including values inherited from a connected surface. */
    val explicitFields: Set<String> = emptySet(),
) {
    val inheritsCutoff: Boolean get() = "AlphaCutoff" !in explicitFields
}

/** A value typed on a node that the preview program reads from `PreviewValues[index]`. */
class ShaderValueSlot(val node: String, val pin: String, val width: Int)

/**
 * The whole graph as one fragment program, for the previews: every node is computed, and the uniform
 * `PreviewNode` picks whose value is drawn, as [previewIndex] numbers them.
 */
class ShaderPreviewCode(
    val libraries: List<ShaderLibrary>,
    val vertexLibraries: List<ShaderLibrary>,
    val vertex: ShaderStageCode,
    val vertexSelection: String,
    val displaced: Set<String>,
    val properties: List<ShaderGraphProperty>,
    val statements: ShaderStageCode,
    val statementNodes: List<String>,
    val inputs: Set<ShaderInput>,
    val previewIndex: Map<String, Int>,
    val spatial: Set<String>,
    val values: List<ShaderValueSlot>,
    val selection: String,
    val principled: Boolean,
    val diagnostics: List<ShaderDiagnostic>,
)

/** Socket types include nested bundle shapes at the specific call site. */
class ShaderGraphTypes internal constructor(
    outputs: Map<Pair<String, String>, GraphValue>,
    inputs: Map<Pair<String, String>, GraphValue>,
) {
    private val outputTypes = outputs.mapValues { it.value.type }
    private val inputTypes = inputs.mapValues { it.value.type }
    private val bundles = outputs.filterValues { it.type == ShaderType.BUNDLE }.mapValues { it.value.sockets() }

    fun output(node: String, pin: String): ShaderType? = outputTypes[node to pin]
    fun input(node: String, pin: String): ShaderType? = inputTypes[node to pin]
    fun bundle(node: String, output: String): List<ShaderSocket> = bundles[node to output].orEmpty()
}

object ShaderGraphCompiler {
    /** Select outputs before walking expressions. No other branches reserve shader resources. */
    fun compile(
        graph: ShaderGraph,
        available: Set<ShaderInput> = graph.target.inputs,
        hints: Map<String, List<ShaderSocket>> = emptyMap(),
        requested: Set<String>? = null,
        linearColor: Boolean = false,
        glsl: ShaderGlslVersions = ShaderGlslVersions(),
        lookup: (String) -> ShaderGraph? = { ShaderMaterials.read(it) },
    ): ShaderGraphCode {
        val resolved = GraphResolution(graph, lookup, hints)
        val master = resolved.master
        val shader = master?.takeIf { it.type == ShaderNodeLibrary.MATERIAL_OUTPUT }?.let { resolved.input(it, "Surface") }
        val explicitFields = shader?.explicitFields.orEmpty()
        val errors = resolved.diagnostics
        val vertex = GraphStage(true, errors, linearColor = linearColor, glslVersion = glsl.vertex)
        val fragment = GraphStage(false, errors, linearColor = linearColor, glslVersion = glsl.fragment)
        val links = linkedSetOf<String>()
        val vertexPins = master?.let { resolved.kind(it).master?.vertexInputs }.orEmpty()
        val outputs = buildMap {
            for ((key, value) in resolved.results()) {
                if (requested != null && key !in requested) continue
                val authored = if (shader != null && key !in vertexPins) {
                    surfaceFieldKey(key) in explicitFields
                } else master != null && resolved.authored(master, key)
                if (authored) links.add(key)
                if (value.type == ShaderType.BUNDLE || value.type == ShaderType.BSDF) continue
                val stage = if (key in vertexPins) vertex else fragment
                put(key, value.code(stage))
            }
        }
        val used = vertex.inputs + fragment.inputs
        (used - available).forEach { errors += ShaderDiagnostic(ShaderProblem.UNAVAILABLE_INPUT, detail = it.name) }
        return ShaderGraphCode(
            ShaderLibrary.ordered(vertex.libraries), ShaderLibrary.ordered(fragment.libraries),
            resolved.properties(vertex, fragment),
            ShaderStageCode(vertex.statements), ShaderStageCode(fragment.statements), outputs, links, used,
            errors.distinct(), resolved.types(), shader?.shading, explicitFields,
        )
    }

    /** Preview uniforms only refer to editable pins in the open document. */
    fun compilePreview(
        graph: ShaderGraph,
        hints: Map<String, List<ShaderSocket>> = emptyMap(),
        lookup: (String) -> ShaderGraph? = { ShaderMaterials.read(it) },
    ): ShaderPreviewCode {
        val resolved = GraphResolution(graph, lookup, hints)
        val values = PreviewValues()
        val fragment = GraphStage(false, resolved.diagnostics, values)
        val vertex = GraphStage(true, arrayListOf(), values)
        val indices = linkedMapOf<String, Int>()
        val displaced = linkedSetOf<String>()
        val offsets = arrayListOf<String>()
        val branches = arrayListOf<String>()

        fun show(node: ShaderGraphNode, expression: String) {
            val index = indices.size
            indices[node.id] = index
            branches += "if (PreviewNode == $index) fragColor = $expression;"
        }

        fun offset(node: ShaderGraphNode, value: GraphValue) {
            val index = indices[node.id] ?: return
            val probe = GraphStage(true, arrayListOf())
            value.code(probe)
            if (probe.diagnostics.isNotEmpty()) return
            val code = coerce(value.code(vertex), value.type, ShaderType.VEC3) ?: return
            displaced += node.id
            offsets += "if (PreviewNode == $index) sg_out_vertex_offset = $code;"
        }

        for (node in resolved.order) {
            val kind = resolved.kind(node)
            if (kind.master != null) continue
            val value = kind.outputs.firstNotNullOfOrNull { output ->
                resolved.value(node, output.name)?.takeIf { it.type.isVector || it.type == ShaderType.TEXTURE }
            } ?: continue
            if (!kind.showsPreview(node)) continue
            val code = value.code(fragment)
            val displayed = if (value.type == ShaderType.TEXTURE) "texture($code, sg_uv)" else code
            val preview = when (kind.previewStyle) {
                ShaderPreviewStyle.DISPLACEMENT -> "sg_show_shape()"
                ShaderPreviewStyle.SIGNED -> coerce(displayed, value.type, ShaderType.VEC3)
                    ?.let { "sg_show_signed($it)" } ?: "sg_show($displayed)"
                ShaderPreviewStyle.VALUE -> "sg_show($displayed)"
            }
            show(node, preview)
            if (kind.previewStyle == ShaderPreviewStyle.DISPLACEMENT) offset(node, value)
        }
        val output = resolved.master
        if (output != null && resolved.kind(output).showsPreview(output)) {
            val result = resolved.results()
            fun code(key: String, fallback: String) = result[key]?.code(fragment) ?: fallback
            when (graph.target) {
                ShaderTarget.SURFACE -> {
                    val explicitFields = resolved.input(output, "Surface")?.explicitFields.orEmpty()
                    fun surfaceValue(key: String, fallback: String) =
                        if (key == SurfaceOutputs.ALPHA_CLIP && "AlphaCutoff" !in explicitFields) {
                            ShaderInput.BASE_CUTOFF.glsl
                        } else code(key, fallback)
                    if (graph.isPrincipled) {
                        val surface = MaterialShading.construct(::surfaceValue)
                        show(output, "sg_principled($surface, sg_normal, sg_position, sg_view_direction, sg_uv)")
                    } else {
                        val color = code(SurfaceOutputs.COLOR, "vec3(1.0)")
                        val alpha = code(SurfaceOutputs.ALPHA, "1.0")
                        val emission = code(SurfaceOutputs.EMISSION, "vec3(0.0)")
                        val cutoff = surfaceValue(SurfaceOutputs.ALPHA_CLIP, "0.0")
                        show(output, "sg_surface($color, $alpha, $emission, $cutoff)")
                    }
                    if (resolved.authored(output, SurfaceOutputs.VERTEX_OFFSET)) {
                        result[SurfaceOutputs.VERTEX_OFFSET]?.let { offset(output, it) }
                    }
                }
                ShaderTarget.POST -> {
                    val color = code(PostOutputs.COLOR, "vec3(1.0)")
                    val alpha = code(PostOutputs.ALPHA, "1.0")
                    show(output, "sg_post($color, $alpha)")
                }
                ShaderTarget.FUNCTION -> result.values.firstOrNull { it.type.isVector }?.let {
                    show(output, "sg_show(${it.code(fragment)})")
                }
            }
        }
        return ShaderPreviewCode(
            ShaderLibrary.ordered(fragment.libraries), ShaderLibrary.ordered(vertex.libraries),
            ShaderStageCode(vertex.statements), offsets.joinToString("\n"), displaced, resolved.properties(vertex, fragment),
            ShaderStageCode(fragment.statements), fragment.owners, fragment.inputs + vertex.inputs, indices,
            resolved.spatial(), values.slots, "fragColor = vec4(0.0);\n" + branches.joinToString("\n"),
            graph.isPrincipled, resolved.diagnostics.distinct(),
        )
    }
}
