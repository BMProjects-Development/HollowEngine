package ru.hollowhorizon.hollowengine.common.scripting.ide.ui

import ru.hollowhorizon.hollowengine.client.ui.style.HssVariableReference
import ru.hollowhorizon.hollowengine.client.ui.style.parseColor
import ru.hollowhorizon.hollowengine.common.scripting.ide.*

private val LocationPattern = Regex("[a-z0-9_.-]+:[a-z0-9_./-]+")

/**
 * Names the tokens of a declaration value, so `margin: 8px 8px 60px 8px` reads as
 * `top=8px right=8px bottom=60px left=8px` right in the editor.
 *
 * Resource locations get a button instead of a label, opening the file they point at.
 */
internal fun hssInlayHints(model: HssDocumentModel, project: ScriptAnalysisProject? = null): List<InlayHint> {
    val hints = ArrayList<InlayHint>()
    for (declaration in model.declarations) {
        val valueStart = declaration.valueStart
        if (valueStart < 0) continue
        val property = UiLanguageCatalog.property(declaration.property) ?: continue
        for (hint in property.hints(declaration.value)) {
            hints += InlayHint(valueStart + hint.offset, "${hint.label}=", tags = listOf(InlayTags.PARAMETER))
        }
        hints += locationHints(declaration.value, valueStart, project)
        hints += colorHints(declaration.value, valueStart)
        hints += variableColorHints(declaration.value, valueStart, model)
    }
    for (variable in model.variables) {
        if (variable.valueStart < 0) continue
        hints += locationHints(variable.value, variable.valueStart, project)
        hints += colorHints(variable.value, variable.valueStart)
        hints += variableColorHints(variable.value, variable.valueStart, model)
    }
    return hints
}

/**
 * A variable that stands for a color shows that color in front of its name. It cannot be picked
 * there: the color belongs to wherever the variable is declared.
 */
private fun variableColorHints(value: String, valueStart: Int, model: HssDocumentModel): List<InlayHint> =
    HssVariableReference.findAll(value).mapNotNull { match ->
        val resolved = model.scope.substitute(match.value).trim()
        val literal = hssColorLiterals(resolved).singleOrNull()?.takeIf { it.text.length == resolved.length }
            ?: return@mapNotNull null
        InlayHint(
            index = valueStart + match.range.first,
            content = listOf(InlayContent.Swatch(literal.argb)),
            tags = listOf(InlayTags.COLOR),
        )
    }.toList()

/**
 * Every color literal in a declaration value gets a clickable chip in front of it, so a stylesheet
 * shows the colors it actually paints and any of them can be re-picked without hand-writing hex.
 */
private fun colorHints(value: String, valueStart: Int): List<InlayHint> =
    hssColorLiterals(value).map { literal ->
        InlayHint(
            index = valueStart + literal.start,
            content = listOf(InlayContent.Swatch(literal.argb)),
            tags = listOf(InlayTags.ACTION, InlayTags.COLOR),
            action = InlayAction.PickColor(
                start = valueStart + literal.start,
                end = valueStart + literal.end,
                literal = literal.text,
            ),
        )
    }

/** A color literal found inside a value, with offsets relative to the value's own start. */
internal data class HssColorLiteral(val start: Int, val end: Int, val text: String, val argb: Int)

private const val HexCandidate = """#[0-9a-fA-F]{3,8}\b"""
private val ColorLiteralRegex = Regex(
    """\balpha\s*\(\s*$HexCandidate\s*,[^)]*\)|$HexCandidate|\brgba?\s*\([^)]*\)|\b(?:transparent|white|black)\b""",
)

internal fun hssColorLiterals(value: String): List<HssColorLiteral> =
    ColorLiteralRegex.findAll(value).mapNotNull { match ->
        val color = runCatching { parseColor(match.value) }.getOrNull() ?: return@mapNotNull null
        HssColorLiteral(match.range.first, match.range.last + 1, match.value, color.toArgb())
    }.toList()

/** Renders a picked color back into a value the stylesheet parses: `#RRGGBB`, or `#RRGGBBAA`. */
internal fun hssColorLiteralText(argb: Int): String {
    val alpha = argb ushr 24 and 0xFF
    val rgb = "%06X".format(argb and 0xFFFFFF)
    return if (alpha == 0xFF) "#$rgb" else "#$rgb" + "%02X".format(alpha)
}

private val TextureLiteral = Regex("""\b(?:image|url)\(\s*(["'][a-z0-9_./:-]*["'])\s*\)""")

/** Open buttons for every resource location inside a declaration value. */
private fun locationHints(value: String, valueStart: Int, project: ScriptAnalysisProject?): List<InlayHint> =
    TextureLiteral.findAll(value).map { match ->
        val token = checkNotNull(match.groups[1])
        val start = valueStart + token.range.first
        InlayHint(
            index = start,
            content = listOf(InlayContent.Icon(InlayIcons.PICK_TEXTURE)),
            tags = listOf(InlayTags.ACTION),
            action = InlayAction.PickTexture(start, start + token.value.length, token.value),
        )
    }.toList() + LocationPattern.findAll(value).mapNotNull { match ->
        val location = match.value
        val target = ResourceLocationTargets.targetOf(location, project) ?: return@mapNotNull null
        InlayHint(
            index = valueStart + match.range.first,
            content = listOf(InlayContent.Icon(InlayIcons.OPEN_RESOURCE)),
            tags = listOf(InlayTags.ACTION, target.tag),
            action = InlayAction.OpenResource(location),
        )
    }.toList()

/** The resource location the caret sits on, if any; used for go-to-definition. */
internal fun hssLocationAt(text: String, offset: Int): String? =
    LocationPattern.findAll(text).firstOrNull { offset in it.range.first..it.range.last + 1 }?.value
