package ru.hollowhorizon.hollowengine.client.shadergraph

/** A public function exported by an asset. The full resource path is part of its identity. */
internal class ShaderFunction(
    val location: String,
    val name: String,
    val kind: ShaderNodeType,
    val graph: ShaderGraph? = null,
    val signature: SlangSignature? = null,
)

internal const val FUNCTION_EXTENSION = ".shadergraph"
internal const val FUNCTION_RETURN = "hollowengine:output/function"
internal const val RETURN_PIN = "Result"

internal val ShaderGraphNode.returnType: ShaderType
    get() = ShaderType.entries.firstOrNull { it.isVector && it.slang == options["result"] } ?: ShaderType.FLOAT

internal val functionReturnNode = shaderNode(FUNCTION_RETURN, ShaderNodeCategory.OUTPUT) {
    master(ShaderTarget.SURFACE)
    option("result", "float", "float2", "float3", "float4")
    pins { node -> listOf(ShaderPinSpec(RETURN_PIN, ShaderPinType.of(node.returnType), listOf(0f))) }
}

internal fun defaultFunctionGraph() = ShaderGraph(
    properties = listOf(ShaderGraphProperty("value")),
    nodes = listOf(
        ShaderGraphNode("argument", ShaderNodeLibrary.PROPERTY, -340f, options = mapOf("property" to "value")),
        ShaderGraphNode("return", FUNCTION_RETURN),
    ),
    links = listOf(ShaderGraphLink("argument", "Out", "return", RETURN_PIN)),
)

internal fun readFunctionGraph(source: String): ShaderGraph {
    val graph = if (source.isBlank()) defaultFunctionGraph() else ShaderGraphFormat.read(source)
    require(graph.target == ShaderTarget.SURFACE && graph.nodes.count { it.type == FUNCTION_RETURN } == 1) {
        "A function graph needs one function return"
    }
    require(graph.properties.distinctBy { it.name }.size == graph.properties.size) { "Duplicate function parameter" }
    require(graph.nodes.none { it.type == ShaderNodeLibrary.SURFACE_OUTPUT || it.type == ShaderNodeLibrary.POST_OUTPUT }) {
        "Save materials as .material"
    }
    return graph
}

/** The graph body is emitted in the caller's stage, with the caller's arguments replacing its properties. */
internal fun graphFunction(location: String, graph: ShaderGraph): ShaderFunction {
    val result = graph.nodes.single { it.type == FUNCTION_RETURN }
    val kind = shaderNode(location, ShaderNodeCategory.MATH) {
        icon("hollowengine:textures/gui/icons/files/shader.svg")
        for (property in graph.properties) {
            input(property.name, *property.default.toFloatArray(), type = ShaderPinType.of(property.type),
                fallback = ShaderInput.MAIN_TEXTURE.takeIf { property.type == ShaderType.TEXTURE })
        }
        output("Out", ShaderPinType.of(result.returnType)) { error("Graph functions must be expanded by the compiler") }
    }
    return ShaderFunction(location, location.substringAfterLast('/').removeSuffix(FUNCTION_EXTENSION), kind, graph)
}

internal fun slangFunctions(location: String, file: SlangFile): List<ShaderFunction> =
    file.functions.distinctBy { it.key }.map { fn ->
        val symbol = buildString {
            for (c in fn.name) {
                if (c == '_' || c.isUpperCase()) append('_')
                append(c.lowercaseChar())
            }
        }
        val id = "$location/$symbol" + fn.arguments.joinToString("") { ".${it.type.slang.lowercase()}" }
        val kind = shaderNode(id, ShaderNodeCategory.MATH) {
            icon(SLANG_ICON)
            pins { fn.inputs.map { it.input() } }
            outputs { fn.outputSpecs(location) }
        }
        ShaderFunction(location, fn.name, kind, signature = fn)
    }

internal fun isShaderFunctionAsset(location: String) =
    location.substringAfter(':').startsWith("shaders/") &&
        (location.endsWith(".slang") || location.endsWith(FUNCTION_EXTENSION))
