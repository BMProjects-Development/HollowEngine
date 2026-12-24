package ru.hollowhorizon.hollowengine.client.shadergraph

import ru.hollowhorizon.hollowengine.common.scripting.ide.SlangScriptingAnalyzer
import ru.hollowhorizon.hollowengine.common.scripting.ide.TokenType
import ru.hollowhorizon.hollowengine.common.scripting.ide.slangImports

internal enum class SlangDirection { IN, OUT, INOUT }

/** Only values readable without supplying arguments can serve as pin defaults. */
internal val ShaderInput.slangPreset: String?
    get() = when (this) {
        ShaderInput.TEXTURE_UV -> "textureUV"
        ShaderInput.SCREEN_UV -> "screenUV"
        ShaderInput.SCENE_DEPTH -> "sceneDepth"
        ShaderInput.LOGICAL_SIZE -> "logicalSize"
        ShaderInput.RESOLUTION -> "resolution"
        ShaderInput.TEXEL_SIZE -> "texelSize"
        ShaderInput.PIXEL_SCALE -> "pixelScale"
        else -> expressionName
    }

internal data class SlangPin(
    val type: ShaderType,
    val name: String,
    val direction: SlangDirection = SlangDirection.IN,
) {
    val declaration get() = "${type.slang} $name"
    val argument get() = when (direction) {
        SlangDirection.IN -> declaration
        SlangDirection.OUT -> "out $declaration"
        SlangDirection.INOUT -> "inout $declaration"
    }

    fun input(source: String? = null): ShaderPinSpec {
        val fallback = when {
            type == ShaderType.TEXTURE -> ShaderInput.MAIN_TEXTURE
            source != null -> ShaderInput.entries.firstOrNull { it.slangPreset == source }
            else -> ShaderInput.forExpression(name)
        }
        return ShaderPinSpec(name, ShaderPinType.of(type), listOf(0f), fallback)
    }
}

internal fun ShaderGraphNode.slangInput(pin: SlangPin): ShaderPinSpec =
    pin.input(if (type == ShaderNodeLibrary.SLANG_INLINE) options["source.${pin.name}"] else null)

internal data class SlangSignature(
    val name: String,
    val result: SlangPin?,
    val arguments: List<SlangPin>,
) {
    val inputs = arguments.filter { it.direction != SlangDirection.OUT }
    val outputs = listOfNotNull(result) + arguments.filter { it.direction != SlangDirection.IN }
    val header get() = "${result?.type?.slang ?: "void"} $name(${arguments.joinToString { it.argument }})"
    val key = "$name(${arguments.joinToString { it.type.slang }})"
}

internal val slangIdentifier = Regex("[A-Za-z_][A-Za-z0-9_]*")
private val whitespace = Regex("""\s+""")
private fun typeOf(name: String) = ShaderType.entries.firstOrNull { it.slang == name }

private fun parseArgument(words: List<String>): SlangPin? {
    if (words.size !in 2..5) return null
    val modifiers = words.dropLast(2)
    if (modifiers.any { it !in listOf("const", "in", "out", "inout", "uniform") }) return null
    val type = typeOf(words[words.size - 2]) ?: return null
    val name = words.last().takeIf(slangIdentifier::matches) ?: return null
    val dir = when {
        "out" in modifiers -> SlangDirection.OUT
        "inout" in modifiers -> SlangDirection.INOUT
        else -> SlangDirection.IN
    }
    if (type == ShaderType.TEXTURE && dir != SlangDirection.IN) return null
    return SlangPin(type, name, dir)
}

internal fun slangPins(text: String): List<SlangPin>? {
    if (text.isBlank()) return emptyList()
    val seen = hashSetOf<String>()
    return text.split(',').map {
        val pin = parseArgument(it.trim().split(whitespace)) ?: return null
        if (!seen.add(pin.name) || pin.direction != SlangDirection.IN) return null
        pin
    }
}

/** Only top-level definitions whose full signature fits graph pins. Leave body parsing to Slang. */
internal fun slangSignatures(source: String): List<SlangSignature> {
    val tokens = SlangScriptingAnalyzer.tokens(source)
        .filter { it.kind != TokenType.COMMENT && it.text.isNotBlank() }.map { it.text }.toList()
    val functions = mutableListOf<SlangSignature>()
    var depth = 0
    var start = 0
    for ((i, token) in tokens.withIndex()) {
        when (token) {
            "{" -> {
                if (depth++ == 0) parseHeader(tokens.subList(start, i))?.let(functions::add)
            }
            "}" -> if (--depth == 0) start = i + 1
            ";" -> if (depth == 0) start = i + 1
        }
    }
    return functions
}

private fun parseHeader(header: List<String>): SlangSignature? {
    if (header.lastOrNull() != ")") return null
    val open = header.lastIndexOf("(")
    if (open < 2) return null
    val name = header[open - 1].takeIf(slangIdentifier::matches) ?: return null
    val resultType = header[open - 2]
    val args = mutableListOf<SlangPin>()
    var start = open + 1
    if (start < header.lastIndex && header.subList(start, header.lastIndex) != listOf("void")) {
        for (i in start..header.lastIndex) {
            if (header[i] == "," || i == header.lastIndex) {
                args += parseArgument(header.subList(start, i)) ?: return null
                start = i + 1
            }
        }
    }
    val result = if (resultType == "void") null else {
        val type = typeOf(resultType)?.takeIf { it.isVector } ?: return null
        var output = "Out"
        while (args.any { it.name == output && it.direction != SlangDirection.IN }) output += "_"
        SlangPin(type, output)
    }
    return SlangSignature(name, result, args).takeIf { it.outputs.isNotEmpty() }
}

internal class SlangFile(val source: String) {
    val imports = slangImports(SlangScriptingAnalyzer.tokens(source)
        .filter { it.kind != TokenType.COMMENT && it.text.isNotBlank() }.toList())

    fun withoutImports(): String = buildString {
        var start = 0
        for (directive in imports) {
            append(source, start, directive.start)
            append(' ')
            start = directive.end
        }
        append(source, start, source.length)
    }

    val functions = slangSignatures(source)
    private val overloaded = functions.groupingBy { it.name }.eachCount()
    fun selector(signature: SlangSignature) = if (overloaded[signature.name] == 1) signature.name else signature.key

    fun select(options: Map<String, String>): SlangSignature? {
        val selected = options["function"] ?: return functions.firstOrNull()
        functions.firstOrNull { it.key == selected }?.let { return it }
        val candidates = functions.filter { it.name == selected }
        if (candidates.size <= 1) return candidates.firstOrNull()
        val legacy = slangPins(options["parameters"].orEmpty())?.map { it.type }
        return candidates.singleOrNull { it.inputs.map { pin -> pin.type } == legacy }
    }
}
