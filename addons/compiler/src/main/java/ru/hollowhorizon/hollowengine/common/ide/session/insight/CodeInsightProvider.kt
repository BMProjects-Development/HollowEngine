package ru.hollowhorizon.hollowengine.common.ide.session.insight

import com.intellij.psi.PsiElement
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.components.resolveToCallCandidates
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.signatures.KaFunctionSignature
import org.jetbrains.kotlin.analysis.api.symbols.*
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtValueArgumentList
import org.jetbrains.kotlin.psi.psiUtil.parentsWithSelf
import ru.hollowhorizon.hollowengine.common.ide.session.KotlinDeclarationRendering
import ru.hollowhorizon.hollowengine.common.ide.session.KotlinParameterDefaults
import ru.hollowhorizon.hollowengine.common.ide.session.ScriptingAnalyzerImpl
import ru.hollowhorizon.hollowengine.common.ide.session.definition.DeclarationSources
import ru.hollowhorizon.hollowengine.common.ide.session.definition.declarationSymbol
import ru.hollowhorizon.hollowengine.common.ide.session.definition.referenceExpressionAt
import ru.hollowhorizon.hollowengine.common.scripting.ide.HoverInfo
import ru.hollowhorizon.hollowengine.common.scripting.ide.SignatureHelp

fun ScriptingAnalyzerImpl.findSignatureHelp(file: KtFile, offset: Int): SignatureHelp? {
    val call = file.callAt(offset) ?: return null
    val argumentList = call.valueArgumentList ?: return null
    val factory = KtPsiFactory(project)
    val sources = DeclarationSources(navigation)
    val candidates = analyze(file) {
        call.resolveToCallCandidates()
            .mapNotNull { candidateInfo ->
                val functionCall = candidateInfo.candidate as? KaFunctionCall<*> ?: return@mapNotNull null
                val signature = functionCall.resolvedSignature()
                val documentation = sources.documentationFor(signature.symbol)?.comment?.text
                    ?.let(::normalizeDocumentationComment)?.let(::formatDocumentationTags)
                val defaults = KotlinParameterDefaults(sources)
                val label = KotlinDeclarationRendering.renderCall(signature, defaults)
                signaturePsi(factory, signature.symbol, label, defaults, call = true, documentation = documentation) to
                    candidateInfo.isInBestCandidates
            }
            .distinctBy { (psi) -> psi.signature.label }
    }
    if (candidates.isEmpty()) return null
    return SignatureHelp(
        anchor = argumentList.leftParenthesis?.textRange?.endOffset ?: argumentList.textRange.startOffset,
        signatures = candidates.map { (psi) -> psi.highlighted(projectStructureProvider) },
        activeSignature = candidates.indexOfFirst { (_, isBest) -> isBest }.coerceAtLeast(0),
        activeParameter = argumentList.activeParameter(offset),
    )
}

fun ScriptingAnalyzerImpl.findHoverInfo(file: KtFile, offset: Int): HoverInfo? {
    val expression = file.referenceExpressionAt(offset) ?: return null
    val sources = DeclarationSources(navigation)
    val (psi, source) = analyze(file) {
        val symbol = expression.declarationSymbol() ?: return@analyze null
        val defaults = KotlinParameterDefaults(sources)
        val label = symbol.render(KotlinDeclarationRendering.hover(defaults))
        if (label.isBlank()) return@analyze null
        signaturePsi(KtPsiFactory(file.project), symbol, label, defaults) to sources.documentationFor(symbol)
    } ?: return null
    val presentation = psi.highlighted(projectStructureProvider)
    val docs = source?.presentation(projectStructureProvider, ::definitionFor)
    return HoverInfo(
        start = expression.textRange.startOffset,
        end = expression.textRange.endOffset,
        signature = presentation.label,
        highlights = presentation.highlights,
        parameters = presentation.parameters,
        documentation = docs?.markdown, documentationLinks = docs?.links.orEmpty(),
        origin = source?.origin(::definitionFor),
    )
}

private fun KtFile.callAt(offset: Int): KtCallExpression? {
    if (textLength == 0) return null
    val safeOffset = offset.coerceIn(0, textLength)
    return sequenceOf(safeOffset, safeOffset - 1)
        .filter { it in 0 until textLength }
        .mapNotNull(::findElementAt)
        .flatMap(PsiElement::parentsWithSelf)
        .filterIsInstance<KtCallExpression>()
        .firstOrNull { call -> call.valueArgumentList?.textRange?.containsOffset(safeOffset) == true }
}

private fun KtValueArgumentList.activeParameter(offset: Int): Int {
    arguments.indexOfFirst { offset <= it.textRange.endOffset }.takeIf { it >= 0 }?.let { return it }
    return arguments.count { it.textRange.endOffset < offset }
}

@Suppress("DEPRECATION")
private fun KaFunctionCall<*>.resolvedSignature(): KaFunctionSignature<*> = partiallyAppliedSymbol.signature

context(session: KaSession)
private fun DeclarationSources.documentationFor(symbol: KaDeclarationSymbol): DocumentationSource? = with(session) {
    val own = documentationFor(symbol.psi)
    if (symbol is KaConstructorSymbol && own?.comment == null) documentationFor(symbol.containingSymbol?.psi) ?: own
    else own
}
