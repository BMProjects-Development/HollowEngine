package ru.hollowhorizon.hollowengine.common.scripting.ide

/** Offsets in the original document, shared by the graph field and the file editor. */
internal data class SlangToken(val start: Int, val text: String, val kind: TokenType) {
    val end get() = start + text.length
}

internal object SlangScriptingAnalyzer : ScriptingAnalyzer {
    internal val keywords = """
        return if else switch case default for while do break continue discard true false
        struct class interface enum namespace typedef typealias using extension generic where
        public private internal static const constexpr let var in out inout uniform groupshared
        cbuffer tbuffer register packoffset import module export extern override this new
        row_major column_major precise nointerpolation linear centroid sample noperspective
        __target_intrinsic differentiable try catch throw throws is as
    """.trimIndent().split(Regex("""\s+""")).toSet()
    private val type = Regex("""(?:bool|int|uint|float|half|double|int64_t|uint64_t)[1-4]?(?:x[1-4])?|void|vector|matrix|(?:RW)?(?:Texture|Sampler)(?:1D|2D|3D|Cube)(?:MS)?(?:Array)?|SamplerState|SamplerComparisonState|(?:RW)?(?:Structured|ByteAddress|Constant)?Buffer""")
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
                        type.matches(name) -> TokenType.CLASS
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

    override fun completions(name: String, text: String, offset: Int, sink: CompletionSink) {
        sink.emit(SlangCompletions.items(text, offset))
    }

    override fun lightweightHighlightLine(name: String, line: String) = highlight(name, line, 0).first()

    /** Keep lexical kinds stable for signature parsing and pin renames. */
    fun styledTokens(text: String, pins: Set<String> = emptySet()) = sequence {
        val parameters = mutableSetOf<String>()
        var previous: TokenType? = null
        var header = false
        var depth = 0
        for (token in tokens(text)) {
            if (token.kind == TokenType.FUNCTION && previous == TokenType.CLASS && depth == 0) header = true
            if (header && token.kind == TokenType.VARIABLE && previous == TokenType.CLASS) parameters += token.text
            val kind = when {
                token.kind == TokenType.VARIABLE && (token.text in pins || token.text in parameters) -> TokenType.PARAMETER
                token.kind == TokenType.FUNCTION && previous != TokenType.CLASS -> TokenType.METHOD
                else -> token.kind
            }
            val rgb = when (kind) {
                TokenType.COMMENT -> 0x8797A6
                TokenType.KEYWORD -> 0xD6A0FF
                TokenType.CLASS -> 0x58D5BF
                TokenType.FUNCTION -> 0xFFE292
                TokenType.METHOD -> 0x8ABFFF
                TokenType.NUMERIC_LITERAL -> 0xFFB988
                TokenType.PARAMETER -> 0xA6DCFF
                TokenType.FIELD -> 0xF5A8C8
                TokenType.STRING -> 0xB6DC95
                TokenType.ANNOTATION -> 0xE2C58C
                TokenType.DEFAULT -> 0xAAB6C5
                else -> 0xE4E9F0
            }
            yield(token to SpanStyle(kind, italic = false, bold = false, highlight = false, colorOverride = rgb or (0xFF shl 24)))
            if (token.text.isBlank() || token.kind == TokenType.COMMENT) continue
            previous = token.kind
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
