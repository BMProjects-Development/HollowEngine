package ru.hollowhorizon.hollowengine.schema.compiler

import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.diagnostics.*
import org.jetbrains.kotlin.diagnostics.rendering.BaseDiagnosticRendererFactory
import org.jetbrains.kotlin.diagnostics.rendering.CommonRenderers
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.analysis.checkers.MppCheckerKind
import org.jetbrains.kotlin.fir.analysis.checkers.context.CheckerContext
import org.jetbrains.kotlin.fir.analysis.checkers.declaration.DeclarationCheckers
import org.jetbrains.kotlin.fir.analysis.checkers.declaration.FirRegularClassChecker
import org.jetbrains.kotlin.fir.analysis.extensions.FirAdditionalCheckersExtension
import org.jetbrains.kotlin.fir.declarations.FirRegularClass
import org.jetbrains.kotlin.fir.declarations.hasAnnotation
import org.jetbrains.kotlin.fir.declarations.primaryConstructorIfAny
import org.jetbrains.kotlin.fir.declarations.processAllDeclarations
import org.jetbrains.kotlin.fir.declarations.utils.isData
import org.jetbrains.kotlin.fir.resolve.toRegularClassSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirRegularClassSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirPropertySymbol
import org.jetbrains.kotlin.fir.types.*
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtElement

internal class SchemaCheckers(session: FirSession) : FirAdditionalCheckersExtension(session) {
    override val declarationCheckers = object : DeclarationCheckers() {
        override val regularClassCheckers = setOf(SchemaClassChecker)
    }
}

internal object SchemaDiagnostics : KtDiagnosticsContainer() {
    val UNSUPPORTED_FIELD = KtDiagnosticFactory1<String>(
        "HOLLOWENGINE_UNSUPPORTED_SCHEMA_FIELD", Severity.ERROR,
        SourceElementPositioningStrategies.DEFAULT, KtElement::class, Messages,
    )

    override fun getRendererFactory(): BaseDiagnosticRendererFactory = Messages

    object Messages : BaseDiagnosticRendererFactory() {
        override val MAP by KtDiagnosticFactoryToRendererMap("HollowEngineSchema") { map ->
            map.put(UNSUPPORTED_FIELD, "{0}", CommonRenderers.STRING)
        }
    }
}

private val markerIds = markers.map(ClassId::topLevel)
private val jvmField = ClassId.topLevel(FqName("kotlin.jvm.JvmField"))
internal val scalars = setOf(
    "Boolean", "Byte", "Short", "Int", "Long", "Float", "Double", "Char", "String",
).mapTo(hashSetOf()) { "kotlin.$it" }
internal val lists = setOf("kotlin.collections.List", "kotlin.collections.MutableList")
internal val sets = setOf("kotlin.collections.Set", "kotlin.collections.MutableSet")
internal val maps = setOf("kotlin.collections.Map", "kotlin.collections.MutableMap")
private val mutableContainers = setOf("kotlin.collections.MutableList", "kotlin.collections.MutableSet", "kotlin.collections.MutableMap")

private object SchemaClassChecker : FirRegularClassChecker(MppCheckerKind.Common) {
    context(context: CheckerContext, reporter: DiagnosticReporter)
    override fun check(declaration: FirRegularClass) {
        if (declaration.classKind != ClassKind.CLASS || !declaration.isData || !declaration.symbol.hasSchema(context.session)) return
        val fields = declaration.symbol.schemaParameters(context.session)
        val names = fields.mapTo(hashSetOf()) { it.name }
        declaration.processAllDeclarations(context.session) { member ->
            if (member is FirPropertySymbol && member.name in names &&
                member.backingFieldSymbol?.hasAnnotation(jvmField, context.session) == true
            ) {
                reporter.reportOn(member.source, SchemaDiagnostics.UNSUPPORTED_FIELD,
                    "Component property '${member.name}' cannot expose its backing field with @JvmField")
            }
        }
        if (fields.none { it.isVar || it.resolvedReturnType.classId?.asSingleFqName()?.asString() in mutableContainers }) return
        for (field in fields) {
            val problem = field.resolvedReturnType.ownershipProblem(context.session, setOf(declaration.symbol.classId))
                ?: continue
            reporter.reportOn(
                field.source, SchemaDiagnostics.UNSUPPORTED_FIELD,
                "Cannot manage component property '${field.name}': $problem",
            )
        }
    }
}

private fun FirRegularClassSymbol.hasSchema(session: FirSession): Boolean =
    markerIds.any { hasAnnotation(it, session) }

private fun FirRegularClassSymbol.schemaParameters(session: FirSession) =
    primaryConstructorIfAny(session)?.valueParameterSymbols.orEmpty()

private fun ConeKotlinType.ownershipProblem(session: FirSession, stack: Set<ClassId>, key: Boolean = false): String? {
    if (this is ConeErrorType) return null
    val symbol = toRegularClassSymbol(session) ?: return "$this has no supported concrete schema type"
    val qualified = symbol.classId.asSingleFqName().asString()
    if (qualified in scalars || symbol.classKind == ClassKind.ENUM_CLASS) return null
    if (key) return "$this is not a stable collection key; use a scalar or enum"
    if (qualified in lists || qualified in sets || qualified in maps) {
        return typeArguments.withIndex().firstNotNullOfOrNull { (index, projection) ->
            val item = (projection as? ConeKotlinTypeProjection)?.type
                ?: return@firstNotNullOfOrNull "$this uses a star projection"
            item.ownershipProblem(session, stack, key = qualified in sets || qualified in maps && index == 0)
        }
    }
    if (!symbol.hasSchema(session) || !symbol.rawStatus.isData || symbol.classKind != ClassKind.CLASS) {
        return "$this needs a supported scalar, a standard collection, or a data class with @SchemaType"
    }
    if (symbol.classId in stack) return "$this makes the property schema recursive"
    return symbol.schemaParameters(session).firstNotNullOfOrNull { field ->
        field.resolvedReturnType.ownershipProblem(session, stack + symbol.classId)?.let { "${field.name}: $it" }
    }
}
