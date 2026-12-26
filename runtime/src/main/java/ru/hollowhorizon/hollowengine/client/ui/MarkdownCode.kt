package ru.hollowhorizon.hollowengine.client.ui

import ru.hollowhorizon.hollowengine.common.scripting.ide.*

internal data class MarkdownCodeSegment(val text: String, val type: TokenType? = null)

/** Unlabelled inline code uses Kotlin; unlabelled fences stay plain. */
internal fun markdownCodeLanguage(language: String?): String? = when (language?.trim()?.substringBefore(' ')?.lowercase()) {
    null, "kt", "kts", "kotlin" -> "kotlin"
    "java" -> "java"
    "json" -> "json"
    else -> null
}

/** Purely presentational: no diagnostics or full semantic analysis, and preserve the original code exactly. */
internal fun markdownCodeSegments(
    text: String,
    language: String?,
    kotlinAnalyzer: ScriptingAnalyzer?,
): List<MarkdownCodeSegment> {
    if (text.isEmpty() || text.length > 16_384 || '\r' in text) return listOf(MarkdownCodeSegment(text))
    val segments = runCatching {
        when (markdownCodeLanguage(language)) {
            "kotlin" -> {
                val tokens = kotlinAnalyzer?.kotlinSyntax(text)?.tokens.orEmpty()
                    .filter { it.start >= 0 && it.end > it.start && it.end <= text.length }.sortedBy { it.start }
                buildList {
                    var offset = 0
                    tokens.forEach { token ->
                        if (token.start >= offset) {
                            if (token.start > offset) add(MarkdownCodeSegment(text.substring(offset, token.start)))
                            add(MarkdownCodeSegment(text.substring(token.start, token.end), token.type))
                            offset = token.end
                        }
                    }
                    if (offset < text.length) add(MarkdownCodeSegment(text.substring(offset)))
                }
            }
            "java", "json" -> {
                val analyzer = if (markdownCodeLanguage(language) == "java") JavaScriptingAnalyzer else JsonScriptingAnalyzer
                buildList {
                    analyzer.highlight("markdown-snippet.${markdownCodeLanguage(language)}", text, -1)
                        .forEachIndexed { index, line ->
                            if (index > 0) add(MarkdownCodeSegment("\n"))
                            line.spans.forEach { (value, style) -> add(MarkdownCodeSegment(value, style.color)) }
                        }
                }
            }
            else -> emptyList()
        }
    }.getOrNull()
    return segments?.takeIf { it.joinToString("") { segment -> segment.text } == text }
        ?: listOf(MarkdownCodeSegment(text))
}
