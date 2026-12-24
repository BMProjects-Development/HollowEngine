package ru.hollowhorizon.hollowengine.client.shadergraph

import ru.hollowhorizon.hollowengine.common.scripting.ide.SlangScriptingAnalyzer
import ru.hollowhorizon.hollowengine.common.scripting.ide.TokenType

internal fun ShaderGraph.addSlangPin(id: String, output: Boolean, type: ShaderType, source: ShaderInput? = null): ShaderGraph {
    val node = node(id)?.takeIf { it.type == ShaderNodeLibrary.SLANG_INLINE } ?: return this
    val signature = node.inlineSignature() ?: return this
    if (output && !type.isVector) return this
    if (source != null && (output || source.type != type || source.slangPreset == null || source !in target.inputs)) return this
    val taken = (signature.inputs + signature.outputs).map { it.name }.toSet()
    val body = node.options["body"] ?: SLANG_BODY
    val base = if (output) "result" else "value"
    val used = SlangScriptingAnalyzer.tokens(body).filter { it.kind == TokenType.VARIABLE }.map { it.text }.toSet()
    val name = source?.slangPreset ?: generateSequence(1) { it + 1 }
        .map { "$base$it" }.first { it !in taken && it !in used }
    if (name in taken) return this
    val pin = SlangPin(type, name)
    val existing = if (output) signature.outputs.drop(1) else signature.inputs
    val changed = withOption(id, if (output) "outputs" else "parameters", (existing + pin).joinToString { it.declaration })
    return when {
        output -> changed.withOption(id, "body", initialAssignment(name) + body)
        source != null -> changed.withOption(id, "source.$name", name)
        else -> changed
    }
}

private fun initialAssignment(name: String) = "$name = 0.0;\n"

/** An edit to one pin, including the wires, defaults and references in the inline body, is one undo step. */
internal fun ShaderGraph.editSlangPin(id: String, output: Boolean, old: String, replacement: SlangPin?): ShaderGraph {
    val node = node(id)?.takeIf { it.type == ShaderNodeLibrary.SLANG_INLINE } ?: return this
    val signature = node.inlineSignature() ?: return this
    val pins = if (output) signature.outputs else signature.inputs
    if (pins.none { it.name == old }) return this
    val primary = output && signature.result?.name == old
    if (primary && replacement == null) return this
    val name = replacement?.name
    if (name != null && name != old) {
        if (!slangIdentifier.matches(name) || SlangScriptingAnalyzer.tokens(name).single().kind != TokenType.VARIABLE) return this
        if ((signature.inputs + signature.outputs).any { it.name == name }) return this
    }
    val options = node.options.toMutableMap()
    if (primary) {
        options["resultName"] = requireNotNull(replacement).name
        options["result"] = replacement.type.slang
    } else {
        val editable = if (output) pins.drop(1) else pins
        options[if (output) "outputs" else "parameters"] = editable
            .mapNotNull { if (it.name == old) replacement else it }.joinToString { it.declaration }
        if (output && name == null) {
            // Only remove an untouched starter line. User expressions belong to the author.
            options["body"]?.let { body -> options["body"] = removeStarter(body, editable, old) }
        } else if (name != null && name != old) {
            val body = options["body"] ?: SLANG_BODY
            options["body"] = SlangScriptingAnalyzer.tokens(body).joinToString("") {
                if (it.kind == TokenType.VARIABLE && it.text == old) name else it.text
            }
        }
    }
    val values = node.values.toMutableMap()
    if (!output) {
        val stored = values.remove(old)
        val preset = options.remove("source.$old") ?: ShaderInput.forExpression(old)?.slangPreset
        val expression = options.remove("expr.$old")
        val expressionType = options.remove("exprType.$old")
        if (replacement != null && replacement.type.isVector) {
            if (stored != null) values[replacement.name] = stored
            // An empty explicit source prevents a new name like "time" from acquiring a fallback.
            if (preset != null || ShaderInput.forExpression(replacement.name) != null) {
                options["source.${replacement.name}"] = preset.orEmpty()
            }
            if (expression != null) options["expr.${replacement.name}"] = expression
            if (expressionType != null) options["exprType.${replacement.name}"] = expressionType
        }
    }
    val updated = node.copy(values = values, options = options)
    if (updated.inlineSignature() == null) return this
    return copy(
        nodes = nodes.map { if (it.id == id) updated else it },
        links = links.mapNotNull { link ->
            when {
                output && link.from == id && link.output == old -> name?.let { link.copy(output = it) }
                !output && link.to == id && link.input == old -> name?.let { link.copy(input = it) }
                else -> link
            }
        },
    )
}

private fun removeStarter(body: String, outputs: List<SlangPin>, name: String): String {
    val starters = outputs.map { initialAssignment(it.name) }.toSet()
    var offset = 0
    for (line in body.lineSequence()) {
        val assignment = "$line\n"
        if (assignment !in starters || !body.startsWith(assignment, offset)) break
        if (assignment == initialAssignment(name)) return body.removeRange(offset, offset + assignment.length)
        offset += assignment.length
    }
    return body
}
