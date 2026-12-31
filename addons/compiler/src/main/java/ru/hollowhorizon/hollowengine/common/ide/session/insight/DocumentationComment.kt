package ru.hollowhorizon.hollowengine.common.ide.session.insight

/** Strip comment decorations, not the Markdown indentation within the comment. */
internal fun normalizeDocumentationComment(raw: String): String? {
    val body = raw.removePrefix("/**").removeSuffix("*/")
    val lines = body.lines().mapIndexed { index, line ->
        val trimmed = line.trimStart()
        when {
            index == 0 -> line.removePrefix(" ")
            trimmed.startsWith("*") -> trimmed.removePrefix("*").removePrefix(" ")
            else -> line
        }
    }.dropWhile(String::isBlank).dropLastWhile(String::isBlank)
    if (lines.isEmpty()) return null
    return if (body.lines().size == 1) lines.single().trimEnd() else lines.joinToString("\n")
}

internal fun formatDocumentationTags(text: String): String = buildString {
    var fence: Pair<Char, Int>? = null
    text.lines().forEachIndexed { index, line ->
        if (index > 0) append('\n')
        val marker = line.trimStart().takeWhile { it == '`' || it == '~' }
        val fenceChar = marker.firstOrNull()
        if (fenceChar != null && marker.length >= 3 && marker.all { it == fenceChar } &&
            (line.length - line.trimStart().length) < 4) {
            val current = fence
            if (current == null) fence = fenceChar to marker.length
            else if (current.first == fenceChar && marker.length >= current.second &&
                line.trimStart().drop(marker.length).isBlank()) fence = null
            append(line)
        } else if (fence != null || !line.startsWith('@')) append(line)
        else {
            val tag = line.substring(1).takeWhile { !it.isWhitespace() }
            val body = line.drop(tag.length + 1).trimStart()
            val title = when (tag) {
                "param" -> "Parameter"
                "return" -> "Returns"
                "throws", "exception" -> "Throws"
                "receiver" -> "Receiver"
                "property" -> "Property"
                "constructor" -> "Constructor"
                "see" -> "See also"
                "sample" -> "Sample"
                "since" -> "Since"
                "author" -> "Author"
                "deprecated" -> "Deprecated"
                else -> null
            }
            if (title == null) append(line)
            else {
                if (length > 1 && this[length - 2] != '\n') append('\n')
                append("**").append(title).append(":**")
                if (body.isNotEmpty()) append(' ').append(body)
            }
        }
    }
}
