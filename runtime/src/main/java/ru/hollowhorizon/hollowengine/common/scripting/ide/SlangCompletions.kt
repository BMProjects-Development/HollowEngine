package ru.hollowhorizon.hollowengine.common.scripting.ide

/** A partial document is common while typing. Collect declarations without invoking the native compiler. */
internal object SlangCompletions {
    private val types = buildList {
        for (type in listOf("float", "half", "int", "uint", "double", "bool")) {
            add(type)
            for (width in 2..4) add("$type$width")
        }
        for (rows in 2..4) for (cols in 2..4) add("float${rows}x$cols")
        addAll(listOf("void", "Sampler2D", "Texture2D", "TextureCube", "SamplerState", "StructuredBuffer", "ConstantBuffer"))
    }
    private val functions = buildMap {
        for (name in "abs acos asin atan ceil cos cosh ddx ddy degrees exp exp2 floor frac fwidth length log log2 normalize radians round rsqrt saturate sign sin sinh sqrt tan tanh transpose trunc any all".split(' ')) {
            put(name, "(x)")
        }
        for (name in "cross distance dot fmod max min mul pow".split(' ')) put(name, "(a, b)")
        put("atan2", "(y, x)")
        put("clamp", "(x, min, max)")
        put("lerp", "(a, b, t)")
        put("smoothstep", "(edge0, edge1, x)")
        put("step", "(edge, x)")
        put("reflect", "(incident, normal)")
        put("refract", "(incident, normal, eta)")
    }
    private val vector = Regex("""(?:float|half|int|uint|double|bool)([1-4])""")
    private val swizzles = listOf("x", "y", "z", "w", "xy", "yx", "xz", "yz", "zw", "xyz", "xyzw",
        "r", "g", "b", "a", "rg", "rgb", "bgr", "rgba")

    fun items(text: String, offset: Int, pins: Map<String, String> = emptyMap()): List<CompletionItem> {
        val caret = offset.coerceIn(0, text.length)
        val tokens = SlangScriptingAnalyzer.tokens(text).filter { it.text.isNotBlank() }.toList()
        val at = tokens.firstOrNull { caret > it.start && caret <= it.end }
        if (at?.kind == TokenType.COMMENT || at?.kind == TokenType.STRING || at?.kind == TokenType.NUMERIC_LITERAL) {
            return emptyList()
        }
        val code = tokens.filterNot { it.kind == TokenType.COMMENT }
        val prefixStart = text.wordStart(caret)
        val declarations = declarations(code, prefixStart, pins)
        val before = code.indexOfLast { it.end <= prefixStart }
        val following = code.firstOrNull { it.start >= (at?.end ?: caret) }
        val insertCall = following?.text != "("
        if (code.getOrNull(before)?.text == ".") {
            val receiver = code.getOrNull(before - 1)?.text
            if (receiver == "he" && receiver !in declarations.values) {
                return listOf(declarationCompletionItem {
                    show = "values"
                    name = "values"
                    tag = CompletionItemTag.PROPERTY
                    tail = "float4[]"
                    val indexed = following?.text == "["
                    insert = if (indexed) "values" else "values[]"
                    moveCaret = if (indexed) 0 else -1
                })
            }
            return members(declarations.values[receiver], insertCall)
        }
        return buildList {
            for ((name, type) in declarations.values) add(value(name, type))
            if ("he" !in declarations.values) add(value("he", "ConstantBuffer<HEGraphConstants>").copy(closeness = CompletionCloseness.SCOPE))
            for (function in declarations.functions) add(function.item(insertCall))
            for ((name, args) in functions) add(Function(name, args).item(insertCall))
            for (type in types) add(declarationCompletionItem {
                show = type
                name = type
                tag = CompletionItemTag.CLASS
            })
            for (keyword in SlangScriptingAnalyzer.keywords) {
                if (keyword !in excludedKeywords) add(CompletionItem.Keyword(keyword, name = keyword))
            }
        }
    }

    private val excludedKeywords = setOf("import", "module", "__target_intrinsic")

    private fun String.wordStart(caret: Int): Int {
        var start = caret
        while (start > 0 && (this[start - 1].isLetterOrDigit() || this[start - 1] == '_')) start--
        return start
    }

    private fun value(id: String, type: String) = declarationCompletionItem {
        name = id
        show = id
        tail = type
        tag = CompletionItemTag.LOCAL_VARIABLE
        closeness = CompletionCloseness.LOCAL
    }

    private fun members(type: String?, insertCall: Boolean): List<CompletionItem> {
        if (type?.startsWith("Texture") == true || type == "Sampler2D") {
            val sampler = if (type == "Sampler2D") "" else "sampler, "
            return listOf(
                Function("Sample", "(${sampler}uv)").item(insertCall),
                Function("SampleLevel", "(${sampler}uv, level)").item(insertCall),
                Function("GetDimensions", "(width, height)").item(insertCall),
            )
        }
        val match = type?.let(vector::matchEntire)
        if (type != null && match == null) return emptyList()
        val width = match?.groupValues?.get(1)?.toInt() ?: 4
        val allowed = "xyzw".take(width) + "rgba".take(width)
        return swizzles.filter { name -> name.all { it in allowed } }.map { name ->
            val base = type?.dropLast(1).orEmpty()
            value(name, if (name.length == 1 || base.isEmpty()) base else "$base${name.length}")
        }
    }

    private data class Function(val id: String, val args: String, val result: String? = null) {
        fun item(insertCall: Boolean) = declarationCompletionItem {
            name = id
            show = id
            middle = args
            tail = result
            insert = if (insertCall) "$id()" else id
            moveCaret = if (insertCall && args != "()") -1 else 0
            tag = CompletionItemTag.FUNCTION
            closeness = if (result == null) CompletionCloseness.DEFAULT else CompletionCloseness.SCOPE
        }
    }

    private data class Declarations(val values: Map<String, String>, val functions: List<Function>)

    private fun declarations(code: List<SlangToken>, start: Int, pins: Map<String, String>): Declarations {
        val functions = mutableListOf<Function>()
        val scopes = mutableListOf(pins.toMutableMap())
        var parameters = mutableMapOf<String, String>()
        var inHeader = false
        var depth = 0
        for ((i, token) in code.withIndex()) {
            val previous = code.getOrNull(i - 1)
            if (depth == 0 && token.kind == TokenType.FUNCTION && previous?.kind == TokenType.CLASS) {
                inHeader = true
                val args = code.subList(i + 2, code.size).asSequence().takeWhile { it.text !in headerEnd }
                    .joinToString(" ") { it.text }.replace(" ,", ",")
                functions += Function(token.text, "($args)", previous.text)
            }
            when (token.text) {
                "{" -> {
                    depth++
                    if (token.start < start) scopes.add(parameters)
                    parameters = mutableMapOf()
                    inHeader = false
                }
                "}" -> {
                    depth = (depth - 1).coerceAtLeast(0)
                    if (token.start < start && scopes.size > 1) scopes.removeLast()
                }
                ";" -> if (inHeader) {
                    parameters.clear()
                    inHeader = false
                }
            }
            if (token.start >= start || token.kind != TokenType.VARIABLE || previous == null) continue
            if (previous.kind == TokenType.CLASS || previous.text == "let" || previous.text == "var") {
                val scope = if (inHeader) parameters else scopes.last()
                scope[token.text] = previous.text
            }
        }
        return Declarations(buildMap { scopes.forEach { putAll(it) } }, functions)
    }

    private val headerEnd = setOf(")", "{", ";")
}
