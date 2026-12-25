package ru.hollowhorizon.hollowengine.common.scripting.ide

/** A qualified import refers exclusively to an indexed asset, never to a compiler search path. */
internal data class SlangImport(val location: String, val start: Int, val end: Int)

internal fun slangImports(code: List<SlangToken>): List<SlangImport> = buildList {
    var depth = 0
    for ((i, token) in code.withIndex()) {
        when (token.text) {
            "{" -> depth++
            "}" -> depth--
            "import" -> {
                if (depth != 0) continue
                var next = i + 1
                val parts = mutableListOf<String>()
                while (next < code.size && modulePart.matches(code[next].text)) {
                    parts += code[next++].text
                    if (code.getOrNull(next)?.text != ".") break
                    next++
                }
                if (parts.size < 2 || code.getOrNull(next)?.text != ";" || code[next - 1].text == ".") continue
                val location = parts.first() + ":shaders/" + parts.drop(1).joinToString("/") + ".slang"
                add(SlangImport(location, token.start, code[next].end))
            }
        }
    }
}

private val modulePart = Regex("[a-z_][a-z0-9_]*")
