package ru.hollowhorizon.hollowengine.common.ide.session.insight

import com.intellij.psi.PsiElement
import com.intellij.psi.impl.source.tree.LeafPsiElement
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.symbols.*
import org.jetbrains.kotlin.lexer.KotlinLexer
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.*
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import ru.hollowhorizon.hollowengine.common.ide.session.KotlinParameterDefaults
import ru.hollowhorizon.hollowengine.common.ide.session.ProjectStructureProviderImpl
import ru.hollowhorizon.hollowengine.common.ide.session.highlight.referenceTokenType
import ru.hollowhorizon.hollowengine.common.ide.session.highlight.symbolTokenType
import ru.hollowhorizon.hollowengine.common.scripting.ide.CallableSignature
import ru.hollowhorizon.hollowengine.common.scripting.ide.CodeInsightHighlight
import ru.hollowhorizon.hollowengine.common.scripting.ide.OccurrenceRange
import ru.hollowhorizon.hollowengine.common.scripting.ide.TokenType

/** Resolve references in their original files after leaving the caller's analysis session. */
internal class SignaturePsi(
    val signature: CallableSignature,
    private val references: Map<Int, KtNameReferenceExpression>,
) {
    fun highlighted(structure: ProjectStructureProviderImpl): CallableSignature {
        if (references.isEmpty()) return signature
        val colors = mutableMapOf<Int, TokenType>()
        for ((file, entries) in references.entries.groupBy { it.value.containingKtFile }) {
            structure.withSourceContext(file) {
                analyze(file) {
                    for ((offset, reference) in entries) {
                        referenceTokenType(reference)?.let { colors[offset] = it }
                    }
                }
            }
        }
        return signature.copy(highlights = signature.highlights.map { highlight ->
            colors[highlight.range.start]?.let { highlight.copy(tokenType = it) } ?: highlight
        })
    }
}

/** Parse declaration fragments in their Kotlin grammar context, returning offsets relative to the rendered text. */
context(session: KaSession)
internal fun signaturePsi(
    factory: KtPsiFactory, symbol: KaDeclarationSymbol, text: String, defaults: KotlinParameterDefaults,
    call: Boolean = false, documentation: String? = null,
): SignaturePsi {
    val (prefix, suffix) = when {
        call || symbol is KaConstructorSymbol || symbol is KaSamConstructorSymbol -> "fun " to ""
        symbol is KaParameterSymbol -> "fun signature(" to ")"
        symbol is KaTypeParameterSymbol -> "class Signature<" to ">"
        symbol is KaEnumEntrySymbol -> "enum class Signature { " to " }"
        else -> "" to ""
    }
    val file = factory.createFile("signature.kt", prefix + text.forSignaturePsi() + suffix)
    val root = file.declarations.firstOrNull()
    val list = when {
        symbol is KaFunctionSymbol -> (root as? KtFunction)?.valueParameterList
        symbol is KaClassSymbol -> (root as? KtClass)?.primaryConstructor?.valueParameterList
        else -> null
    }
    fun PsiElement.range() = OccurrenceRange(textRange.startOffset - prefix.length, textRange.endOffset - prefix.length)
    val highlights = mutableListOf<CodeInsightHighlight>()
    val nameType = with(session) {
        when {
            symbol is KaConstructorSymbol || symbol is KaSamConstructorSymbol -> TokenType.CLASS
            symbol is KaFunctionSymbol && symbol.isExtension -> TokenType.EXTENSION_RECEIVER
            symbol is KaFunctionSymbol && symbol.containingSymbol is KaClassLikeSymbol -> TokenType.METHOD
            else -> TokenType.FUNCTION
        }
    }
    for (leaf in file.collectDescendantsOfType<LeafPsiElement>()) {
        val range = leaf.range()
        if (range.start < 0 || range.end > text.length) continue
        val type = when (leaf.elementType) {
            KtTokens.AT, KtTokens.COLON -> if (leaf.parent is KtAnnotationEntry) TokenType.ANNOTATION else continue
            in KtTokens.KEYWORDS -> TokenType.KEYWORD
            in KtTokens.SOFT_KEYWORDS -> if (leaf.parent is KtModifierList) TokenType.KEYWORD else continue
            KtTokens.INTEGER_LITERAL, KtTokens.FLOAT_LITERAL -> TokenType.NUMERIC_LITERAL
            in KtTokens.STRINGS, KtTokens.OPEN_QUOTE, KtTokens.CLOSING_QUOTE, KtTokens.ESCAPE_SEQUENCE -> TokenType.STRING
            KtTokens.IDENTIFIER -> when (leaf.parent) {
                is KtNamedFunction -> nameType
                is KtParameter -> TokenType.VALUE_ARGUMENT_NAME
                is KtProperty -> symbolTokenType(symbol)
                is KtEnumEntry -> TokenType.PROPERTY_IDENTIFIER
                else -> when {
                    leaf.getParentOfType<KtAnnotationEntry>(true) != null -> TokenType.ANNOTATION
                    leaf.getParentOfType<KtTypeReference>(true) != null -> TokenType.CLASS
                    leaf.parent is KtClassOrObject || leaf.parent is KtTypeParameter || leaf.parent is KtTypeAlias -> TokenType.CLASS
                    else -> TokenType.DEFAULT
                }
            }
            else -> continue
        }
        highlights += CodeInsightHighlight(range, type)
    }
    val references = mutableMapOf<Int, KtNameReferenceExpression>()
    val renderedParameters = if (symbol is KaValueParameterSymbol) (root as? KtFunction)?.valueParameters
        else list?.parameters
    for (parameter in renderedParameters.orEmpty()) {
        val target = parameter.defaultValue ?: continue
        val source = defaults.sourceExpression(parameter) ?: continue
        if (!target.textMatches(source.text)) continue
        val shift = target.range().start - source.textRange.startOffset
        for (reference in PsiTreeUtil.collectElementsOfType(source, KtNameReferenceExpression::class.java)) {
            references[reference.getReferencedNameElement().textRange.startOffset + shift] = reference
        }
    }
    val parameters = list?.parameters.orEmpty().map { it.range() }
    val start = list?.leftParenthesis?.range()?.start ?: 0
    val signature = CallableSignature(
        label = text, parameters = parameters, highlights = highlights, documentation = documentation,
        presentation = OccurrenceRange(start, text.length),
    )
    return SignaturePsi(signature, references)
}

/**
 * The renderer uses the reserved token `...` for omitted expressions. Kotlin's parser stops at
 * that token. Give it an identifier of equal width, leaving quoted names and literals intact.
 */
private fun String.forSignaturePsi(): String {
    if ("..." !in this) return this
    val lexer = KotlinLexer()
    lexer.start(this)
    val source = toCharArray()
    while (lexer.tokenType != null) {
        if (lexer.tokenType == KtTokens.RESERVED) source.fill('x', lexer.tokenStart, lexer.tokenEnd)
        lexer.advance()
    }
    return source.concatToString()
}
