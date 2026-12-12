package ru.hollowhorizon.hollowengine.common.compiler.isolated

import org.jetbrains.kotlin.config.AnalysisFlags
import org.jetbrains.kotlin.diagnostics.impl.BaseDiagnosticsCollector
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.analysis.checkers.MppCheckerKind
import org.jetbrains.kotlin.fir.declarations.DirectDeclarationsAccess
import org.jetbrains.kotlin.fir.declarations.FirClassLikeDeclaration
import org.jetbrains.kotlin.fir.declarations.FirFile
import org.jetbrains.kotlin.fir.declarations.FirScript
import org.jetbrains.kotlin.fir.languageVersionSettings
import org.jetbrains.kotlin.fir.pipeline.SingleModuleFrontendOutput
import org.jetbrains.kotlin.fir.pipeline.resolveAndCheckFir
import org.jetbrains.kotlin.fir.pipeline.runCheckers
import org.jetbrains.kotlin.fir.resolve.ScopeSession
import org.jetbrains.kotlin.fir.resolve.transformers.*
import org.jetbrains.kotlin.fir.resolve.transformers.plugin.FirCompanionGenerationProcessor
import org.jetbrains.kotlin.fir.scopes.impl.FirScriptDeclarationsScope
import org.jetbrains.kotlin.fir.withFileAnalysisExceptionWrapping

/**
 * Kotlin 2.4's companion and supertype processors descend into classes and REPL snippets but skip
 * FirScript. Give just these two pass the script's class declarations in their original file scope.
 * Type resolution also needs the same lexical script scope as body resolution for sibling classes.
 * Symbols, owners and imports stay intact. All other phases, including checkers, see the script.
 */
@OptIn(DirectDeclarationsAccess::class)
internal fun resolveAndCheckScripts(
    session: FirSession, files: List<FirFile>, diagnostics: BaseDiagnosticsCollector,
): SingleModuleFrontendOutput {
    val classes = files.associateWith { file ->
        file.declarations.filterIsInstance<FirScript>()
            .flatMap { it.declarations.filterIsInstance<FirClassLikeDeclaration>() }
    }
    if (classes.values.all { it.isEmpty() }) return resolveAndCheckFir(session, files, diagnostics)

    val scopes = ScopeSession()
    val typeResolver = object : FirTypeResolveTransformer(session, scopes) {
        override fun transformScript(script: FirScript, data: Any?): FirScript = withScopeCleanup {
            addScopes(listOf(FirScriptDeclarationsScope(session, script)))
            super.transformScript(script, data)
        }
    }
    for (processor in createAllCompilerResolveProcessors(session, scopes)) {
        processor.beforePhase()
        try {
            when (processor) {
                is FirGlobalResolveProcessor -> processor.process(files)
                is FirTransformerBasedResolveProcessor -> for (file in files) {
                    withFileAnalysisExceptionWrapping(file) {
                        val declarations = classes.getValue(file)
                        if (processor is FirTypeResolveProcessor && declarations.isNotEmpty()) {
                            typeResolver.transformFile(file, null)
                        } else if (declarations.isNotEmpty() && (processor is FirCompanionGenerationProcessor || processor is FirSupertypeResolverProcessor)) {
                            val original = file.declarations.toList()
                            file.replaceDeclarations(original.filterNot { it is FirScript } + declarations)
                            try {
                                processor.processFile(file)
                            } finally {
                                file.replaceDeclarations(original)
                            }
                        } else processor.processFile(file)
                    }
                }
            }
        } finally {
            processor.afterPhase()
        }
    }
    if (!session.languageVersionSettings.getFlag(AnalysisFlags.headerMode)) {
        session.runCheckers(scopes, files, diagnostics, MppCheckerKind.Common)
    }
    return SingleModuleFrontendOutput(session, scopes, files)
}
