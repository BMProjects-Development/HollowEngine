package ru.hollowhorizon.hollowengine.schema.compiler

import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar
import org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.declarations.FirClassLikeDeclaration
import org.jetbrains.kotlin.fir.declarations.FirRegularClass
import org.jetbrains.kotlin.fir.declarations.utils.isData
import org.jetbrains.kotlin.fir.extensions.*
import org.jetbrains.kotlin.fir.extensions.predicate.DeclarationPredicate
import org.jetbrains.kotlin.fir.types.ConeKotlinType
import org.jetbrains.kotlin.fir.types.FirResolvedTypeRef
import org.jetbrains.kotlin.fir.types.constructClassLikeType
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName

internal const val API = "ru.hollowhorizon.hollowengine.api"
internal val markers = listOf(FqName("$API.Registerable"), FqName("$API.SchemaType"))
internal val componentType = ClassId.topLevel(FqName("$API.schema.ComponentSpec"))

@OptIn(ExperimentalCompilerApi::class)
class SchemaPluginRegistrar : CompilerPluginRegistrar() {
    override val pluginId = "ru.hollowhorizon.hollowengine.schema"
    override val supportsK2 = true

    override fun ExtensionStorage.registerExtensions(configuration: CompilerConfiguration) {
        FirExtensionRegistrarAdapter.registerExtension(SchemaFirRegistrar())
        IrGenerationExtension.registerExtension(SchemaIrGeneration())
    }
}

private class SchemaFirRegistrar : FirExtensionRegistrar() {
    override fun ExtensionRegistrarContext.configurePlugin() {
        +::ComponentSupertypes
        +::SchemaCheckers
        registerDiagnosticContainers(SchemaDiagnostics)
    }
}

/** Make the typed component API available during both script analysis and normal compilation. */
private class ComponentSupertypes(session: FirSession) : FirSupertypeGenerationExtension(session) {
    private val annotated = DeclarationPredicate.create { annotated(markers) }

    override fun FirDeclarationPredicateRegistrar.registerPredicates() {
        register(annotated)
    }

    override fun needTransformSupertypes(declaration: FirClassLikeDeclaration): Boolean =
        declaration is FirRegularClass && declaration.classKind == ClassKind.CLASS &&
            declaration.isData && session.predicateBasedProvider.matches(
            annotated,
            declaration
        )

    override fun computeAdditionalSupertypes(
        classLikeDeclaration: FirClassLikeDeclaration,
        resolvedSupertypes: List<FirResolvedTypeRef>,
        typeResolver: TypeResolveService,
    ): List<ConeKotlinType> = listOf(componentType.constructClassLikeType())
}
