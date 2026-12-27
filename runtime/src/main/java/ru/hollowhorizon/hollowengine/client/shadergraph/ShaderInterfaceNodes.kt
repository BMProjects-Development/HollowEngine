package ru.hollowhorizon.hollowengine.client.shadergraph

import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeCategory.*
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.COMBINE_BUNDLE
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.SEPARATE_BUNDLE
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.JOIN_BUNDLE
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.FUNCTION_INPUT
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.FUNCTION_OUTPUT
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.FUNCTION_CALL
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.MATERIAL_OUTPUT
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.PRINCIPLED
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.UNLIT
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.BASE_SURFACE

/** A placed node owns its signature, including links that need repairing while a dependency is edited. */
internal object ShaderInterfaceNodes {
    private val interfaces = setOf(COMBINE_BUNDLE, SEPARATE_BUNDLE, JOIN_BUNDLE, FUNCTION_INPUT, FUNCTION_OUTPUT, FUNCTION_CALL, MATERIAL_OUTPUT)
    private val fixed by lazy {
        listOf(PRINCIPLED, UNLIT, BASE_SURFACE).associateWith { type ->
            shaderNode(type, if (type == BASE_SURFACE) INPUT else SHADING) {
                noPreview()
                if (type == BASE_SURFACE) {
                    port("Surface", ShaderType.BUNDLE)
                } else {
                    if (type == UNLIT) option("color_space", "linear", "srgb")
                    input("Surface", type = ShaderPinType.BUNDLE)
                    for (socket in if (type == PRINCIPLED) principledFields else unlitFields) field(socket)
                    port("BSDF", ShaderType.BSDF)
                }
            }
        }
    }

    val all get() = interfaces.mapNotNull { kind(ShaderGraphNode("", it)) } + fixed.values

    fun kind(node: ShaderGraphNode): ShaderNodeType? {
        val category = when (node.type) {
            COMBINE_BUNDLE, SEPARATE_BUNDLE, JOIN_BUNDLE -> BUNDLE
            FUNCTION_INPUT, FUNCTION_OUTPUT, FUNCTION_CALL -> FUNCTION
            MATERIAL_OUTPUT -> OUTPUT
            else -> return null
        }
        return shaderNode(node.type, category) {
            if (node.type != MATERIAL_OUTPUT) noPreview()
            when (node.type) {
                COMBINE_BUNDLE -> {
                    node.fields.forEach { field(it) }
                    port("Bundle", ShaderType.BUNDLE)
                }
                SEPARATE_BUNDLE -> {
                    input("Bundle", type = ShaderPinType.BUNDLE)
                    node.fields.forEach { port(it.name, it.type) }
                }
                JOIN_BUNDLE -> {
                    node.fields.ifEmpty { joinInputs }.forEach { input(it.name, type = ShaderPinType.BUNDLE) }
                    port("Bundle", ShaderType.BUNDLE)
                }
                FUNCTION_INPUT -> node.fields.forEach { port(it.name, it.type) }
                FUNCTION_OUTPUT -> {
                    master(ShaderTarget.FUNCTION)
                    node.fields.forEach { field(it) }
                }
                FUNCTION_CALL -> {
                    node.fields.forEach { field(it) }
                    node.results.forEach { port(it.name, it.type) }
                }
                MATERIAL_OUTPUT -> {
                    master(ShaderTarget.SURFACE, SurfaceOutputs.VERTEX_OFFSET)
                    input("Surface", type = ShaderPinType.BSDF)
                    input(SurfaceOutputs.VERTEX_OFFSET, 0f, 0f, 0f, type = ShaderPinType.VEC3)
                    node.fields.forEach { field(it) }
                }
            }
        }
    }

    private fun ShaderNodeBuilder.port(name: String, type: ShaderType) =
        output(name, ShaderPinType.of(type)) { error("Graph interface socket was not resolved: $name") }

    private fun ShaderNodeBuilder.field(socket: ShaderSocket) {
        input(socket.name, *socket.default.toFloatArray(), type = ShaderPinType.of(socket.type),
            color = socket.type == ShaderType.COLOR || socket.name in colorInputs)
    }

    private val colorInputs = setOf("BaseColor", "Emission")
    private val joinInputs = listOf(ShaderSocket("A", ShaderType.BUNDLE), ShaderSocket("B", ShaderType.BUNDLE))
    val unlitFields = listOf(
        ShaderSocket("BaseColor", ShaderType.VEC3, listOf(1f, 1f, 1f)),
        ShaderSocket("Alpha", ShaderType.FLOAT, listOf(1f)),
        ShaderSocket("Emission", ShaderType.VEC3, listOf(0f, 0f, 0f)),
        ShaderSocket("AlphaCutoff", ShaderType.FLOAT, listOf(0f)),
    )
    val principledFields = unlitFields + listOf(
        ShaderSocket("Roughness", ShaderType.FLOAT, listOf(0.5f)),
        ShaderSocket("Metallic", ShaderType.FLOAT, listOf(0f)),
        ShaderSocket("Normal", ShaderType.VEC3, listOf(0f, 0f, 1f)),
        ShaderSocket("Occlusion", ShaderType.FLOAT, listOf(1f)),
        ShaderSocket("IOR", ShaderType.FLOAT, listOf(1.5f)),
        ShaderSocket("Coat", ShaderType.FLOAT, listOf(0f)),
        ShaderSocket("CoatRoughness", ShaderType.FLOAT, listOf(0.1f)),
    )

    fun defaultFunction() = ShaderGraph(
        target = ShaderTarget.FUNCTION,
        nodes = listOf(
            ShaderGraphNode("input", FUNCTION_INPUT, -280f),
            ShaderGraphNode("output", FUNCTION_OUTPUT, 80f),
        ),
    )

    fun call(path: String, graph: ShaderGraph): ShaderGraphNode {
        val args: List<ShaderSocket>
        val results: List<ShaderSocket>
        when (graph.target) {
            ShaderTarget.FUNCTION -> {
                args = graph.nodes.singleOrNull { it.type == FUNCTION_INPUT }?.fields.orEmpty()
                results = graph.nodes.singleOrNull { it.type == FUNCTION_OUTPUT }?.fields.orEmpty()
            }
            ShaderTarget.SURFACE -> {
                args = graph.properties.map { ShaderSocket(it.name, it.type, it.default, label = it.label) }
                results = listOf(ShaderSocket("Surface", ShaderType.BUNDLE)) +
                    graph.nodes.singleOrNull { it.type == MATERIAL_OUTPUT }?.fields.orEmpty()
            }
            ShaderTarget.POST -> error("A post-processing graph cannot be called as a material")
        }
        return ShaderGraphNode("call", FUNCTION_CALL, options = mapOf("path" to path), fields = args, results = results)
    }
}
