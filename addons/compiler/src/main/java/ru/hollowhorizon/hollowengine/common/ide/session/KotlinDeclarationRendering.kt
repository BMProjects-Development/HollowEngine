package ru.hollowhorizon.hollowengine.common.ide.session

import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.base.KaContextReceiversOwner
import org.jetbrains.kotlin.analysis.api.renderer.base.KaKeywordsRenderer
import org.jetbrains.kotlin.analysis.api.renderer.base.annotations.KaRendererAnnotationsFilter
import org.jetbrains.kotlin.analysis.api.renderer.base.annotations.renderers.KaAnnotationArgumentsRenderer
import org.jetbrains.kotlin.analysis.api.renderer.base.contextReceivers.KaContextReceiversRenderer
import org.jetbrains.kotlin.analysis.api.renderer.base.contextReceivers.renderers.KaContextReceiverListRenderer
import org.jetbrains.kotlin.analysis.api.renderer.declarations.KaCallableReturnTypeFilter
import org.jetbrains.kotlin.analysis.api.renderer.declarations.KaDeclarationRenderer
import org.jetbrains.kotlin.analysis.api.renderer.declarations.bodies.KaParameterDefaultValueRenderer
import org.jetbrains.kotlin.analysis.api.renderer.declarations.impl.KaDeclarationRendererForSource
import org.jetbrains.kotlin.analysis.api.renderer.declarations.modifiers.renderers.KaRendererKeywordFilter
import org.jetbrains.kotlin.analysis.api.renderer.declarations.modifiers.renderers.KaRendererVisibilityModifierProvider
import org.jetbrains.kotlin.analysis.api.renderer.declarations.renderers.KaDeclarationNameRenderer
import org.jetbrains.kotlin.analysis.api.renderer.declarations.renderers.KaTypeParametersRenderer
import org.jetbrains.kotlin.analysis.api.renderer.declarations.renderers.callables.*
import org.jetbrains.kotlin.analysis.api.renderer.types.KaTypeRenderer
import org.jetbrains.kotlin.analysis.api.signatures.KaCallableSignature
import org.jetbrains.kotlin.analysis.api.signatures.KaFunctionSignature
import org.jetbrains.kotlin.analysis.api.symbols.*
import org.jetbrains.kotlin.analysis.api.symbols.markers.KaNamedSymbol
import org.jetbrains.kotlin.analysis.utils.printer.PrettyPrinter
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.types.Variance
import ru.hollowhorizon.hollowengine.common.ide.session.definition.DeclarationSources

/** Shared declaration formats. Only call sites carry substituted types and parameter names. */
internal object KotlinDeclarationRendering {
    private val source = KaDeclarationRendererForSource.WITH_SHORT_NAMES.with {
        returnTypeFilter = KaCallableReturnTypeFilter.ALWAYS
        propertyAccessorsRenderer = KaPropertyAccessorsRenderer.NONE
        samConstructorRenderer = KaSamConstructorSymbolRenderer.AS_FUNCTION
        constructorRenderer = ConstructorCall
    }

    fun hover(defaults: KotlinParameterDefaults) = source.with {
        parameterDefaultValueRenderer = defaults
        annotationRenderer = annotationRenderer.with { annotationArgumentsRenderer = KaAnnotationArgumentsRenderer.NONE }
        typeRenderer = typeRenderer.with { annotationsRenderer = annotationRenderer }
        modifiersRenderer = modifiersRenderer.with {
            visibilityProvider = KaRendererVisibilityModifierProvider.WITH_IMPLICIT_VISIBILITY
        }
    }

    val search = source.with {
        annotationRenderer = annotationRenderer.with { annotationFilter = KaRendererAnnotationsFilter.NONE }
    }

    fun search(sources: DeclarationSources) = search.with {
        parameterDefaultValueRenderer = KotlinParameterDefaults(sources, "…")
    }

    private val call = source.with {
        annotationRenderer = annotationRenderer.with { annotationFilter = KaRendererAnnotationsFilter.NONE }
        keywordsRenderer = KaKeywordsRenderer.NONE
        modifiersRenderer = modifiersRenderer.with {
            keywordsRenderer = KaKeywordsRenderer.AS_WORD.with {
                keywordFilter = KaRendererKeywordFilter { _, owner -> owner is KaValueParameterSymbol }
            }
        }
        typeParametersRenderer = KaTypeParametersRenderer.NO_TYPE_PARAMETERS
        callableReceiverRenderer = NoReceiver
        contextReceiversRenderer = contextReceiversRenderer.with { contextReceiverListRenderer = NoReceiver }
    }

    context(session: KaSession)
    fun renderCompletion(signature: KaCallableSignature<*>): String = renderCall(signature, null)

    context(session: KaSession)
    fun renderCall(signature: KaCallableSignature<*>, defaults: KotlinParameterDefaults?): String = with(session) {
        val rendering = CallSite(signature, completion = defaults == null)
        val renderer = call.with {
            returnTypeRenderer = rendering
            nameRenderer = rendering
            parameterDefaultValueRenderer = defaults ?: KaParameterDefaultValueRenderer.NO_DEFAULT_VALUE
        }
        signature.symbol.render(renderer)
    }

    /** Source syntax uses the keyword constructor. A call is identified by its class name. */
    private object ConstructorCall : KaConstructorSymbolRenderer {
        override fun renderSymbol(
            analysisSession: KaSession, symbol: KaConstructorSymbol, declarationRenderer: KaDeclarationRenderer,
            printer: PrettyPrinter,
        ): Unit = with(analysisSession) {
            val owner = symbol.containingDeclaration as? KaNamedSymbol ?: return
            declarationRenderer.nameRenderer.renderName(analysisSession, owner, declarationRenderer, printer)
            declarationRenderer.valueParametersRenderer.renderValueParameters(analysisSession, symbol, declarationRenderer, printer)
        }
    }

    private object NoReceiver : KaCallableReceiverRenderer, KaContextReceiverListRenderer {
        override fun renderReceiver(
            analysisSession: KaSession, symbol: KaReceiverParameterSymbol, declarationRenderer: KaDeclarationRenderer,
            printer: PrettyPrinter,
        ) = Unit

        override fun renderContextReceivers(
            analysisSession: KaSession, owner: KaContextReceiversOwner, contextReceiversRenderer: KaContextReceiversRenderer,
            typeRenderer: KaTypeRenderer, printer: PrettyPrinter,
        ) = Unit
    }

    private class CallSite(
        private val signature: KaCallableSignature<*>,
        private val completion: Boolean,
    ) : KaCallableReturnTypeRenderer, KaDeclarationNameRenderer {
        private val parameters = (signature as? KaFunctionSignature<*>)?.valueParameters.orEmpty().associateBy { it.symbol }

        override fun renderName(
            analysisSession: KaSession, name: Name, symbol: KaNamedSymbol?, declarationRenderer: KaDeclarationRenderer,
            printer: PrettyPrinter,
        ) {
            val parameter = (symbol as? KaValueParameterSymbol)?.let(parameters::get)
            if (completion && parameter == null) return
            KaDeclarationNameRenderer.QUOTED.renderName(analysisSession, parameter?.name ?: name, symbol, declarationRenderer, printer)
        }

        override fun renderReturnType(
            analysisSession: KaSession, symbol: KaCallableSymbol, declarationRenderer: KaDeclarationRenderer,
            printer: PrettyPrinter,
        ) {
            if (symbol is KaConstructorSymbol) return
            val parameter = (symbol as? KaValueParameterSymbol)?.let(parameters::get)
            val type = parameter?.returnType ?: signature.returnType
            val variance = if (parameter == null) Variance.OUT_VARIANCE else Variance.IN_VARIANCE
            val approximated = declarationRenderer.declarationTypeApproximator.approximateType(analysisSession, type, variance)
            declarationRenderer.typeRenderer.renderType(analysisSession, approximated, printer)
        }
    }
}
