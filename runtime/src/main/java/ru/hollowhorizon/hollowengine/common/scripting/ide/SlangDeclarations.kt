package ru.hollowhorizon.hollowengine.common.scripting.ide

/** A tolerant index over the original tokens. Retain source ranges for generic and overloaded signatures. */
internal class SlangDeclarations(pins: Map<String, String>) {
    data class Function(val name: String, val arguments: String, val result: String)
    private class Struct(val parameters: List<String>, val fields: MutableMap<String, String> = linkedMapOf())

    val values = pins.toMutableMap()
    val functions = linkedSetOf<Function>()
    private val structs = linkedMapOf<String, Struct>()
    val types get() = structs.keys

    private fun tokens(text: String) = SlangScriptingAnalyzer.tokens(text)
        .filter { it.text.isNotBlank() && it.kind != TokenType.COMMENT }.toList()

    fun imports(code: List<SlangToken>, resolve: (String) -> String?) {
        val visited = hashSetOf<String>()
        val pending = ArrayDeque(slangImports(code))
        while (pending.isNotEmpty()) {
            val location = pending.removeFirst().location
            if (!visited.add(location)) continue
            val source = resolve(location) ?: continue
            val imported = tokens(source)
            index(source, imported)
            pending.addAll(slangImports(imported))
        }
    }

    fun fields(type: String): Map<String, String> {
        val target = when (type.substringBefore('<')) {
            "ConstantBuffer", "ParameterBlock" -> type.substringAfter('<').substringBeforeLast('>')
            else -> type
        }
        val struct = structs[target.substringBefore('<')] ?: return emptyMap()
        val args = target.substringAfter('<', "").substringBeforeLast('>').split(',').map(String::trim)
        val substitutions = struct.parameters.zip(args).toMap()
        return struct.fields.mapValues { (_, field) -> substitutions[field] ?: field }
    }

    fun index(text: String, code: List<SlangToken> = tokens(text), caret: Int = text.length) {
        fun word(i: Int) = code.getOrNull(i)?.text
        fun endOf(i: Int, open: String, close: String): Int? {
            var depth = 0
            for (j in i until code.size) {
                when (word(j)) {
                    open -> depth++
                    close -> if (--depth == 0) return j
                    "{", ";", "}" -> return null
                }
            }
            return null
        }
        fun afterGeneric(i: Int) = if (word(i) == "<") endOf(i, "<", ">")?.plus(1) ?: i else i
        val scopes = mutableListOf(values)
        var pendingParameters = linkedMapOf<String, String>()
        var owner: Struct? = null
        var depth = 0
        var i = 0
        while (i < code.size) {
            val token = code[i++]
            val visible = token.start < caret
            when (token.text) {
                "struct", "class", "interface" -> {
                    val name = word(i) ?: continue
                    val next = afterGeneric(i + 1)
                    val parameters = if (next == i + 1) emptyList() else code.subList(i + 2, next - 1)
                        .filter { it.kind == TokenType.VARIABLE }.map { it.text }
                    owner = Struct(parameters)
                    structs[name] = owner
                    i = next
                }
                "{" -> {
                    depth++
                    if (visible) scopes.add(pendingParameters)
                    pendingParameters = linkedMapOf()
                }
                "}" -> {
                    if (visible && scopes.size > 1) scopes.removeLast()
                    depth = (depth - 1).coerceAtLeast(0)
                    if (depth == 0) owner = null
                }
                ";" -> {
                    pendingParameters.clear()
                    if (depth == 0) owner = null
                }
                else -> {
                    if (token.kind != TokenType.CLASS && token.kind != TokenType.VARIABLE &&
                        token.text != "let" && token.text != "var") continue
                    val nameAt = afterGeneric(i)
                    val name = code.getOrNull(nameAt) ?: continue
                    if (name.kind != TokenType.VARIABLE && name.kind != TokenType.FUNCTION) continue
                    val type = code.subList(i - 1, nameAt).joinToString("") { it.text }
                    val open = afterGeneric(nameAt + 1)
                    if (depth == 0 && word(open) == "(") {
                        val close = endOf(open, "(", ")") ?: continue
                        functions += Function(name.text, text.substring(code[open].start, code[close].end), type)
                        pendingParameters.clear()
                        for (p in open + 1 until close) {
                            val param = afterGeneric(p + 1)
                            if (param >= close || code[param].kind != TokenType.VARIABLE) continue
                            if (code[p].kind == TokenType.CLASS || code[p].kind == TokenType.VARIABLE) {
                                pendingParameters[code[param].text] = code.subList(p, param).joinToString("") { it.text }
                            }
                        }
                        i = close + 1
                    } else if (owner != null && depth == 1) {
                        owner.fields[name.text] = type
                    } else if (visible && name.end <= caret) {
                        scopes.last()[name.text] = type
                    }
                }
            }
        }
        for (scope in scopes.drop(1)) values.putAll(scope)
    }
}
