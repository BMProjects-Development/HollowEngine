package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import ru.hollowhorizon.hollowengine.client.shadergraph.SlangPin
import ru.hollowhorizon.hollowengine.client.shadergraph.constantDeclarations
import ru.hollowhorizon.hollowengine.client.ui.ide.toUi
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.common.scripting.ide.SlangScriptingAnalyzer

internal fun slangInsight(arguments: List<SlangPin>, constants: List<String> = emptyList()): UiCodeInsight {
    val pins = arguments.associate { it.name to it.type.slang }
    val declarations = constantDeclarations(constants)
    val revision = 31L * pins.hashCode() + declarations.hashCode()
    return UiCodeInsight(
        highlighter = UiSyntaxHighlighter { text ->
            SlangScriptingAnalyzer.styledTokens(text, pins.keys).mapNotNull { (token, style) ->
                if (token.text.isBlank()) null else UiTextHighlight(token.start, token.end, style.toUi())
            }.toList()
        },
        completions = object : UiCompletionContributor {
            override val closeOnDelimiter = true
            override fun complete(context: UiCompletionContext): List<UiTextCompletion> {
                if (context.intentions) return emptyList()
                return SlangScriptingAnalyzer.candidates(context.text, context.caret, pins, declarations).map { it.toUi() }
            }
        },
        highlightRevision = revision,
        completionRevision = revision,
    )
}
