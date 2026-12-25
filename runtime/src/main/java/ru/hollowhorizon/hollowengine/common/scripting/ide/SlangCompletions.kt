package ru.hollowhorizon.hollowengine.common.scripting.ide

/** A partial document is common while typing. Collect declarations without invoking the native compiler. */
internal object SlangCompletions {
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
    val intrinsicNames get() = functions.keys

    private val swizzles = listOf("x", "y", "z", "w", "xy", "yx", "xz", "yz", "zw", "xyz", "xyzw",
        "r", "g", "b", "a", "rg", "rgb", "bgr", "rgba")

    fun items(
        text: String, offset: Int, pins: Map<String, String>, prelude: String,
        resolve: (String) -> String? = { null },
    ): List<CompletionItem> {
        val caret = offset.coerceIn(0, text.length)
        val tokens = SlangScriptingAnalyzer.tokens(text).filter { it.text.isNotBlank() }.toList()
        val at = tokens.firstOrNull { caret > it.start && caret <= it.end }
        if (at?.kind == TokenType.COMMENT || at?.kind == TokenType.STRING || at?.kind == TokenType.NUMERIC_LITERAL) {
            return emptyList()
        }
        val code = tokens.filterNot { it.kind == TokenType.COMMENT }
        val prefixStart = text.wordStart(caret)
        val declarations = SlangDeclarations(pins)
        if (prelude.isNotEmpty()) declarations.index(prelude)
        if (code.any { it.text == "import" }) {
            declarations.imports(code, resolve)
        }
        declarations.index(text, code, prefixStart)
        val before = code.indexOfLast { it.end <= prefixStart }
        val following = code.firstOrNull { it.start >= (at?.end ?: caret) }
        val insertCall = following?.text != "("
        if (code.getOrNull(before)?.text == ".") {
            val receiver = code.getOrNull(before - 1)?.text
            val type = declarations.values[receiver] ?: return emptyList()
            return declarations.fields(type).map { (name, fieldType) -> value(name, fieldType) } +
                members(type, insertCall)
        }
        return buildList {
            for ((name, type) in declarations.values) add(value(name, type))
            for (fn in declarations.functions) add(Function(fn.name, fn.arguments, fn.result).item(insertCall))
            for ((name, args) in functions) add(Function(name, args).item(insertCall))
            for (type in declarations.types + SlangTypes.names) add(declarationCompletionItem {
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

    private fun members(type: String, insertCall: Boolean): List<CompletionItem> {
        val baseType = type.substringBefore("<")
        if (baseType in SlangTypes.textures || baseType in SlangTypes.samplers) {
            val sampler = if (baseType in SlangTypes.samplers) "" else "sampler, "
            return listOf(
                Function("Sample", "(${sampler}uv)").item(insertCall),
                Function("SampleLevel", "(${sampler}uv, level)").item(insertCall),
                Function("GetDimensions", "(width, height)").item(insertCall),
            )
        }
        val (base, width) = SlangTypes.vectors[type] ?: return emptyList()
        val allowed = "xyzw".take(width) + "rgba".take(width)
        return swizzles.filter { name -> name.all { it in allowed } }.map { name ->
            value(name, if (name.length == 1) base else "$base${name.length}")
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
}
