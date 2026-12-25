package ru.hollowhorizon.hollowengine.common.scripting.ide

/** Offsets in the original document, shared by the graph field and the file editor. */
internal data class SlangToken(val start: Int, val text: String, val kind: TokenType) {
    val end get() = start + text.length
}

internal class SlangFileAnalyzer(private val resolve: (String) -> String?) :
    LocalCompletionAnalyzer, ScriptingAnalyzer by SlangScriptingAnalyzer {
    override fun candidates(text: String, offset: Int) = SlangCompletions.items(text, offset, emptyMap(), "", resolve)

    override fun completions(name: String, text: String, offset: Int, sink: CompletionSink) {
        sink.emit(candidates(text, offset))
    }
}

internal object SlangScriptingAnalyzer : LocalCompletionAnalyzer {
    internal val keywords = """
        return if else switch case default for while do break continue discard true false
        struct class interface enum namespace typedef typealias using extension generic where
        public private internal static const constexpr let var in out inout uniform groupshared
        cbuffer tbuffer register packoffset import module export extern override this new
        row_major column_major precise nointerpolation linear centroid sample noperspective
        __target_intrinsic differentiable try catch throw throws is as
    """.trimIndent().split(Regex("""\s+""")).toSet()
    private val word = Regex("""[a-zA-Z_]\w*""")
    private val number = Regex("""(?:0[xX][\da-fA-F]+|0[bB][01]+|(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?)[fFhHuUlL]*""")

    fun tokens(text: String): Sequence<SlangToken> = sequence {
        var i = 0
        while (i < text.length) {
            val start = i
            val c = text[i++]
            val kind = when {
                c.isWhitespace() -> {
                    while (i < text.length && text[i].isWhitespace()) i++
                    TokenType.DEFAULT
                }
                c == '/' && text.getOrNull(i) == '/' -> {
                    while (i < text.length && text[i] != '\n' && text[i] != '\r') i++
                    TokenType.COMMENT
                }
                c == '/' && text.getOrNull(i) == '*' -> {
                    val end = text.indexOf("*/", i + 1)
                    i = if (end < 0) text.length else end + 2
                    TokenType.COMMENT
                }
                c == '"' || c == '\'' -> {
                    while (i < text.length && text[i] != '\n' && text[i] != '\r') {
                        val ch = text[i++]
                        if (ch == c) break
                        if (ch == '\\' && i < text.length) i++
                    }
                    TokenType.STRING
                }
                c == '#' -> {
                    while (i < text.length && text[i].isLetter()) i++
                    TokenType.ANNOTATION
                }
                c == '_' || c in 'A'..'Z' || c in 'a'..'z' -> {
                    val name = requireNotNull(word.matchAt(text, start)).value
                    i = start + name.length
                    var next = i
                    while (next < text.length && text[next].isWhitespace()) next++
                    when {
                        name in keywords -> TokenType.KEYWORD
                        name in SlangTypes.names -> TokenType.CLASS
                        text.getOrNull(next) == '(' -> TokenType.FUNCTION
                        text.getOrNull(start - 1) == '.' -> TokenType.FIELD
                        else -> TokenType.VARIABLE
                    }
                }
                c in '0'..'9' || (c == '.' && i < text.length && text[i] in '0'..'9') -> {
                    i = requireNotNull(number.matchAt(text, start)).range.last + 1
                    TokenType.NUMERIC_LITERAL
                }
                else -> TokenType.DEFAULT
            }
            yield(SlangToken(start, text.substring(start, i), kind))
        }
    }

    override fun diagnostic(name: String, text: String): List<Diagnostic> = emptyList()

    override fun candidates(text: String, offset: Int) = candidates(text, offset, emptyMap(), "")

    fun candidates(text: String, offset: Int, pins: Map<String, String>, declarations: String) =
        SlangCompletions.items(text, offset, pins, declarations)

    override fun lightweightHighlightLine(name: String, line: String) = highlight(name, line, 0).first()

    /** Keep lexical kinds stable for signature parsing and pin renames. */
    fun styledTokens(text: String, pins: Set<String> = emptySet()) = sequence {
        val all = tokens(text).toList()
        val code = all.filter { it.text.isNotBlank() && it.kind != TokenType.COMMENT }
        val declarations = SlangDeclarations(emptyMap())
        declarations.index(text, code, caret = 0)
        val functions = declarations.functions.mapTo(hashSetOf()) { it.name }
        val parameters = mutableSetOf<String>()
        var index = 0
        var header = false
        var depth = 0
        for (token in all) {
            val previous = code.getOrNull(index - 1)
            val significant = code.getOrNull(index) === token
            val call = significant && code.getOrNull(index + 1)?.text == "("
            val afterType = previous?.kind == TokenType.CLASS || previous?.text in declarations.types
            if (call && afterType && depth == 0) header = true
            if (header && token.kind == TokenType.VARIABLE && afterType && !call) parameters += token.text
            val kind = when {
                !significant -> token.kind
                previous?.text == "." && (token.kind == TokenType.FIELD || token.kind == TokenType.VARIABLE ||
                    token.kind == TokenType.FUNCTION) -> if (call) TokenType.METHOD else TokenType.FIELD
                token.text in SlangTypes.primitiveNames && !call -> TokenType.KEYWORD
                token.text in declarations.types -> TokenType.CLASS
                call && (token.kind == TokenType.FUNCTION || token.kind == TokenType.VARIABLE) -> when {
                    afterType || token.text in functions -> TokenType.FUNCTION
                    token.text in SlangCompletions.intrinsicNames -> TokenType.EXTENSION_RECEIVER
                    else -> TokenType.FUNCTION
                }
                token.kind == TokenType.VARIABLE && (token.text in pins || token.text in parameters) -> TokenType.PARAMETER
                else -> token.kind
            }
            yield(token to SpanStyle(kind, italic = false, bold = false, highlight = false))
            if (!significant) continue
            index++
            when (token.text) {
                "{" -> {
                    depth++
                    header = false
                }
                "}" -> {
                    depth = (depth - 1).coerceAtLeast(0)
                    if (depth == 0) parameters.clear()
                }
                ";" -> if (depth == 0) {
                    parameters.clear()
                    header = false
                }
            }
        }
    }

    override fun highlight(name: String, text: String, offset: Int): List<TextLine> = buildList {
        var spans = arrayListOf<Pair<String, SpanStyle>>()
        for ((token, style) in styledTokens(text)) {
            token.text.lineSequence().forEachIndexed { index, part ->
                if (index > 0) {
                    add(TextLine(spans, arrayListOf()))
                    spans = arrayListOf()
                }
                if (part.isNotEmpty()) spans.add(part to style)
            }
        }
        add(TextLine(spans, arrayListOf()))
    }
}
