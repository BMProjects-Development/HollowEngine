package ru.hollowhorizon.hollowengine.common.scripting.ide.ui

import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.material
import ru.hollowhorizon.hollowengine.client.ui.style.*
import ru.hollowhorizon.hollowengine.common.scripting.ide.*

private val ShaderCall = Regex("""\bshader\(""", RegexOption.IGNORE_CASE)

private fun HssDocumentModel.graph(path: String) = ShaderMaterials.read(unquote(scope.substitute(path)))

internal fun materialCompletions(before: String, model: HssDocumentModel): List<CompletionItem>? {
    val open = ShaderCall.findAll(before).lastOrNull()?.range?.last ?: return null
    if (runCatching { findFunctionClose(before, open) }.isSuccess) return null
    val args = before.substring(open + 1)
    val parts = splitValueTokens(args + "?", ',')
    val prefix = parts.last().text.dropLast(1)
    if (parts.size == 1) {
        val quote = prefix.firstOrNull()?.takeIf { it == '"' || it == '\'' }
        return ShaderMaterials.graphs.keys.filter { name ->
            name.startsWith(prefix.trimStart('"', '\'')) && ShaderMaterials.supportsUi(name)
        }.sorted().map { path ->
            declarationCompletionItem {
                show = path
                insert = if (quote == null) "\"$path\"" else path
                name = path
                tag = CompletionItemTag.PROPERTY
                fqName = null
                tail = "POST"
            }
        }
    }
    val graph = model.graph(parts.first().text)?.takeIf { it.target == ShaderTarget.POST } ?: return emptyList()
    val used = parts.drop(1).dropLast(1).map { it.text.substringBefore(':').trim() }
    val value = ':' in prefix
    return graph.properties.filter {
        it.name !in used && if (value) it.name == prefix.substringBefore(':').trim()
        else completionMatches(prefix.trim(), it.name)
    }.map { property ->
        val default = property.defaultLiteral()
        declarationCompletionItem {
            show = if (value) default else property.name
            name = show
            insert = if (value) default else "${property.name}: "
            tag = CompletionItemTag.PROPERTY
            fqName = null
            middle = if (value) null else ": ${property.type.glsl}"
            tail = if (value) property.type.glsl else default
        }
    }
}

internal fun materialDiagnostics(
    value: String, base: Int, model: HssDocumentModel, offsets: LineOffsets,
): List<Diagnostic> = buildList {
    if (base < 0) return@buildList
    for (match in ShaderCall.findAll(value)) {
        val start = match.range.last + 1
        val close = runCatching { findFunctionClose(value, start - 1) }.getOrNull() ?: continue
        val parts = splitValueTokens(value.substring(start, close), ',')
        fun report(part: HssValueToken, message: String) {
            add(offsets.diagnostic(base + start + part.start, base + start + part.end, Severity.ERROR, message))
        }
        val path = parts.firstOrNull() ?: HssValueToken("", -1, 0)
        val graph = model.graph(path.text)
        if (graph == null || graph.target != ShaderTarget.POST) {
            report(path, if (graph == null) "Unknown material ${path.text}" else "Expected POST, found ${graph.target}")
            continue
        }
        val code = ShaderMaterials.inspect(unquote(model.scope.substitute(path.text)))
        if (code == null || code.diagnostics.isNotEmpty()) {
            report(path, "Invalid post effect ${path.text}")
            continue
        }
        if (ShaderInput.NODE_POSITION in code.inputs) {
            report(path, "UI filters cannot access the position of a world effect node")
            continue
        }
        val used = mutableSetOf<String>()
        for (part in parts.drop(1)) {
            val key = part.text.substringBefore(':').trim()
            val arg = part.text.substringAfter(':', "").trim()
            val problem = when {
                arg.isEmpty() -> "Expected a named shader argument"
                !used.add(key) -> "Duplicate material property '$key'"
                graph.property(key) == null -> "Unknown material property '$key'"
                else -> try {
                    material(path.text) { argument(key, model.scope.substitute(arg)) }.problems(graph)[key]
                } catch (e: IllegalArgumentException) {
                    e.message ?: "Invalid value for '$key'"
                }
            }
            if (problem != null) report(part, problem)
        }
    }
}
