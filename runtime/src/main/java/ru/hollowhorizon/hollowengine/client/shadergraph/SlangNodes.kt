package ru.hollowhorizon.hollowengine.client.shadergraph

/** Each instance has its own namespace, even when two resources export the same function. */
internal class SlangFunction(val node: String, val name: String, val body: String? = null, val file: String? = null) {
    fun source(): String {
        require(slangIdentifier.matches(name)) { "Invalid Slang function name" }
        val text = body ?: ShaderMaterials.slangSource(requireNotNull(file))
        // Resource packs may not direct the native compiler to the local file system or supply
        // target-language intrinsics. No preprocessor, escaped lines, imports or module directives.
        require(!forbidden.containsMatchIn(text)) { "Use self-contained Slang functions without directives or imports" }
        return text
    }

    private companion object {
        val forbidden = Regex("""[#\\\x00]|\b(?:import|include|implementing|module|__\w+)\b""")
    }
}

private const val PARAMETERS = "float2 uv, float time"
internal const val SLANG_BODY = "return float3(uv, 0.5 + 0.5 * sin(time));"
private const val FILE = "hollowengine:shaders/graph/waves.slang"

/** Register a typed Slang block directly from an addon or RegisterShaderNodesEvent. */
fun ShaderNodeBuilder.slangFunction(parameters: String, result: ShaderType, body: String) {
    require(result.isVector)
    val arguments = requireNotNull(slangPins(parameters)?.map { it.input() }) { "Invalid Slang parameters: $parameters" }
    pins { arguments }
    output("Out", ShaderPinType.of(result)) {
        call(SlangFunction(node.id, "evaluate", "${result.slang} evaluate($parameters) {\n$body\n}"))
    }
}

private fun ShaderNodeBuilder.resultType() {
    option("result", "float", "float2", "float3", "float4", default = "float3")
}

private fun ShaderTypeContext.resultType(): ShaderPinType? =
    ShaderType.entries.firstOrNull { it.isVector && it.slang == (node.options["result"] ?: "float3") }?.let(ShaderPinType::of)

internal val ShaderGraphNode.slangLocation get() = options["file"] ?: FILE
internal val ShaderGraphNode.slangFile get() = ShaderMaterials.slangFile(slangLocation).getOrNull()

internal fun ShaderGraphNode.inlineSignature(): SlangSignature? {
    val inputs = slangPins(options["parameters"] ?: PARAMETERS) ?: return null
    val type = ShaderType.entries.firstOrNull { it.isVector && it.slang == (options["result"] ?: "float3") } ?: return null
    val result = SlangPin(type, options["resultName"] ?: "Out")
    val extra = slangPins(options["outputs"].orEmpty()) ?: return null
    if (!slangIdentifier.matches(result.name) || extra.any { pin ->
            !pin.type.isVector || pin.name == result.name || inputs.any { it.name == pin.name }
        }) return null
    return SlangSignature("evaluate", result, inputs + extra.map { it.copy(direction = SlangDirection.OUT) })
}

internal fun ShaderGraphNode.slangSignature(): SlangSignature? = when (type) {
    ShaderNodeLibrary.SLANG_FILE -> slangFile?.select(options)
    ShaderNodeLibrary.SLANG_INLINE -> inlineSignature()
    else -> null
}

/** The first output issues the call. All other pins read the same call's out/inout locals. */
internal fun SlangSignature.outputSpecs(source: String? = null): List<ShaderOutputSpec> = outputs.mapIndexed { index, pin ->
    ShaderOutputSpec(pin.name, ShaderPinType.of(pin.type), null) {
        if (index != 0) return@ShaderOutputSpec localPrefix + pin.name
        val function = if (source != null || node.type == ShaderNodeLibrary.SLANG_FILE) {
            SlangFunction(node.id, name, file = source ?: node.slangLocation)
        } else {
            SlangFunction(node.id, name, "$header {\n${option("body")}\n}")
        }
        val args = arguments.map { arg ->
            if (arg.direction == SlangDirection.IN) input(arg.name)
            else {
                val local = localPrefix + arg.name
                val initial = if (arg.direction == SlangDirection.INOUT) " = ${input(arg.name)}" else ""
                before.append("${arg.type.slang} $local$initial; ")
                local
            }
        }
        val invocation = call(function, args)
        if (result != null) invocation else {
            before.append("$invocation; ")
            localPrefix + pin.name
        }
    }
}

internal const val SLANG_ICON = "hollowengine:textures/gui/icons/files/slang.svg"

private fun functionNode(file: Boolean) = shaderNode(
    if (file) ShaderNodeLibrary.SLANG_FILE else ShaderNodeLibrary.SLANG_INLINE, ShaderNodeCategory.MATH,
) {
    group("expression")
    icon(SLANG_ICON)
    if (file) {
        slangFile(FILE, "waves")
    } else {
        slang("body", SLANG_BODY)
    }
    pins { node -> node.slangSignature()?.inputs?.map(node::slangInput).orEmpty() }
    check { node ->
        if (node.slangSignature() != null) null else {
            val issue = if (file) ShaderMaterials.slangFile(node.slangLocation).exceptionOrNull()?.message
                ?: "Select a supported Slang function in ${node.slangLocation}"
            else "Use unique Slang identifiers and supported pin types"
            ShaderDiagnostic(ShaderProblem.SLANG_ERROR, node.id, issue)
        }
    }
    // Keep an output to display diagnostics and retain links while the source is being edited.
    outputs { node ->
        node.slangSignature()?.outputSpecs() ?: listOf(ShaderOutputSpec("Out", ShaderPinType.VEC3, null) {
            if (file && ShaderMaterials.slangFile(node.slangLocation).isFailure) {
                // Source loading reports the same resource diagnostic in a standalone preview.
                call(SlangFunction(node.id, "evaluate", file = node.slangLocation))
            } else "float3(0)"
        })
    }
}

internal val ShaderGraphNode.constantName get() = options["name"] ?: "value"

internal val ShaderGraph.constantNames get() = nodes.asSequence()
    .filter { it.type == ShaderNodeLibrary.SLANG_CONSTANT }
    .map { it.constantName }.filter(slangIdentifier::matches).distinct().toList()

internal val slangNodes = listOf(
    functionNode(false),
    functionNode(true),
    shaderNode(ShaderNodeLibrary.SLANG_CONSTANT, ShaderNodeCategory.INPUT) {
        group("value")
        icon(SLANG_ICON)
        text("name", "value")
        resultType()
        check { node ->
            if (slangIdentifier.matches(node.constantName)) null
            else ShaderDiagnostic(ShaderProblem.SLANG_ERROR, node.id, "Invalid Slang constant name")
        }
        output("Out", typeOf = { resultType() }) {
            if (slangIdentifier.matches(node.constantName)) "he.${node.constantName}.${"xyzw".take(outputType.width)}"
            else shaderLiteral(outputType, emptyList())
        }
    },
)
