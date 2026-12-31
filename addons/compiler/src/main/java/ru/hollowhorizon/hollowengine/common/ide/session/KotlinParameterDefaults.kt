package ru.hollowhorizon.hollowengine.common.ide.session

import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.renderer.declarations.bodies.KaParameterDefaultValueRenderer
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.utils.printer.PrettyPrinter
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtParameter
import ru.hollowhorizon.hollowengine.common.ide.session.definition.DeclarationSources

private const val MaxDefaultExpressionLength = 32

/** Shows the expression as written, without evaluating code or expanding constant references. */
internal class KotlinParameterDefaults(
    private val sources: DeclarationSources,
    private val omitted: String = "...",
) : KaParameterDefaultValueRenderer {
    private val expressions = mutableMapOf<String, KtExpression>()

    fun sourceExpression(parameter: KtParameter): KtExpression? = expressions[parameter.name]

    override fun renderDefaultValue(analysisSession: KaSession, symbol: KaValueParameterSymbol, printer: PrettyPrinter) {
        if (!symbol.hasDefaultValue) return
        val parameter = with(analysisSession) { symbol.declaringParameter()?.sourceParameter() }
        val expression = parameter?.defaultValue
        val short = expression?.takeIf { it.textLength in 1..MaxDefaultExpressionLength }
            ?.takeUnless { PsiTreeUtil.hasErrorElements(it) }
            ?.takeUnless { '\n' in it.text || '\r' in it.text }
        if (short != null) expressions[symbol.name.asString()] = short
        printer.append(short?.text ?: omitted)
    }

    /** Overriding parameters may be renamed. Their positions still correspond. */
    context(session: KaSession)
    private fun KaValueParameterSymbol.declaringParameter(): KaValueParameterSymbol? = with(session) {
        if (hasDeclaredDefaultValue) return this@declaringParameter
        val owner = containingDeclaration as? KaFunctionSymbol ?: return null
        val index = owner.valueParameters.indexOf(this@declaringParameter)
        if (index < 0) return null
        val inherited = owner.allOverriddenSymbols.filterIsInstance<KaFunctionSymbol>()
        val expected = if (owner.isActual) {
            owner.getExpectsForActual().asSequence().filterIsInstance<KaFunctionSymbol>()
        } else emptySequence()
        (inherited + expected).mapNotNull { it.valueParameters.getOrNull(index) }
            .filter { it.hasDeclaredDefaultValue }.distinct().singleOrNull()
    }

    context(session: KaSession)
    private fun KaValueParameterSymbol.sourceParameter(): KtParameter? = with(session) {
        val parameter = psi as? KtParameter
        if (parameter != null && !parameter.containingKtFile.isCompiled) return parameter
        val owner = containingDeclaration as? KaFunctionSymbol ?: return null
        val declaration = owner.psi?.let(sources::attachedDeclaration)?.element
        val parameters = when (declaration) {
            is KtFunction -> declaration.valueParameters
            is KtClass -> declaration.primaryConstructorParameters
            else -> return null
        }
        val symbols = owner.valueParameters
        if (parameters.size != symbols.size) return null
        parameters.getOrNull(symbols.indexOf(this@sourceParameter))?.takeIf { it.name == name.asString() }
    }
}
