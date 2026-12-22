package ru.hollowhorizon.hollowengine.client.shadergraph

import ru.hollowhorizon.hollowengine.common.scripting.ide.SlangScriptingAnalyzer
import ru.hollowhorizon.hollowengine.common.scripting.ide.TokenType

internal fun ShaderGraphNode.pinExpression(pin: String) = options["expr.$pin"]

internal fun renamePinProperty(source: String, old: String, name: String) =
    SlangScriptingAnalyzer.tokens(source).joinToString("") {
        if (it.kind == TokenType.VARIABLE && it.text == old) name else it.text
    }

internal fun ShaderGraphNode.initialExpression(pin: ShaderPinSpec): String {
    pin.fallback?.slangPreset?.let { return it }
    val numbers = values[pin.name]?.takeIf { it.isNotEmpty() } ?: pin.default
    return shaderLiteral(pin.type.fixed ?: ShaderType.ofWidth(numbers.size.coerceIn(1, 4)), numbers)
}

/** A wire overrides, but does not erase, the expression or the original constant. */
fun ShaderGraph.withPinExpression(id: String, pin: String, source: String?): ShaderGraph = copy(
    nodes = nodes.map {
        if (it.id != id) it else {
            val key = "expr.$pin"
            it.copy(options = if (source == null) it.options - key - "exprType.$pin" else it.options + (key to source))
        }
    },
)

internal fun ShaderGraph.expressionPins() = buildList {
    properties.filter { slangIdentifier.matches(it.name) }.forEach { add(SlangPin(it.type, it.name)) }
    for (input in target.inputs) {
        val name = input.slangPreset ?: continue
        if (property(name) == null) add(SlangPin(input.type, name))
    }
}

/** Only free names are passed to the private Slang function. Slang type-checks the expression itself. */
internal class ShaderPinExpression(val source: String, graph: ShaderGraph, type: String?) {
    private val tokens = SlangScriptingAnalyzer.tokens(source).toList()
    private val names = tokens.filter { it.kind == TokenType.VARIABLE }.map { it.text }.toSet()
    val properties = graph.properties.filter { it.name in names }
    val inputs = ShaderInput.entries.filter { it.slangPreset in names && graph.property(it.slangPreset.orEmpty()) == null }
    val fragmentOnly = inputs.any { it.fragmentOnly } || tokens.any {
        it.kind == TokenType.FUNCTION && it.text in derivatives
    }
    val valid = source.isNotBlank() && tokens.none { it.text in forbidden || it.kind == TokenType.ANNOTATION }
    private val parameters = properties.map { SlangPin(it.type, it.name) } +
        inputs.map { SlangPin(it.type, requireNotNull(it.slangPreset)) }
    val resultType by lazy {
        ShaderType.entries.firstOrNull { it.isVector && it.slang == type } ?: run {
            // The legacy width parser understands vector operations but has no buffer indexing syntax.
            val normalized = constantRead.replace(source, "float4(0.0)")
            ShaderExpression.parse(normalized).width { name ->
                parameters.find { it.name == name }?.type?.width
            }?.let(ShaderType::ofWidth)
        }
    }

    fun call(node: String, result: ShaderType, bindings: Map<String, String>, functions: MutableList<SlangFunction>): String {
        val args = properties.map { bindings[it.name] ?: propertyUniform(it.name) } + inputs.map { it.glsl }
        val actual = resultType ?: result
        val header = "${actual.slang} evaluate(${parameters.joinToString { it.declaration }})"
        val index = functions.size
        functions += SlangFunction(node, "evaluate", "$header { return (\n$source\n); }")
        val call = "heNode$index::evaluate(${args.joinToString()})"
        return requireNotNull(coerce(call, actual, result))
    }

    companion object {
        private val constantRead = Regex("""\bhe\s*\.\s*values\s*\[\s*\d+\s*]""")
        private val derivatives = setOf("ddx", "ddy", "fwidth", "ddx_fine", "ddy_fine", "ddx_coarse", "ddy_coarse")
        private val forbidden = setOf(";", "{", "}", "return", "discard")
    }
}
