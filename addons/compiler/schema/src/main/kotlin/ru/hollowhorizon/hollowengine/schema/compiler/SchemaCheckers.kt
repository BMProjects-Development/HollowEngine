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
import org.jetbrains.kotlin.fir.analysis.checkers.declaration.FirScriptChecker
import org.jetbrains.kotlin.fir.analysis.extensions.FirAdditionalCheckersExtension
import org.jetbrains.kotlin.fir.declarations.*
import org.jetbrains.kotlin.fir.declarations.utils.isData
import org.jetbrains.kotlin.fir.resolve.toRegularClassSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirPropertySymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirRegularClassSymbol
import org.jetbrains.kotlin.fir.types.*
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtElement

internal class SchemaCheckers(session: FirSession) : FirAdditionalCheckersExtension(session) {
    override val declarationCheckers = object : DeclarationCheckers() {
        override val scriptCheckers = setOf(NodeSchemaChecker)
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
private val componentBase = ClassId.topLevel(FqName("ru.hollowhorizon.hollowengine.common.scene.Component"))
private val localField = ClassId.topLevel(FqName("$API.Local"))
private val exposed = listOf("Persistent", "Syncable").map { ClassId.topLevel(FqName("$API.$it")) }
private val jvmField = ClassId.topLevel(FqName("kotlin.jvm.JvmField"))
private val serializableAnnotation = ClassId.topLevel(FqName("kotlinx.serialization.Serializable"))
private val polymorphicAnnotation = ClassId.topLevel(FqName("kotlinx.serialization.Polymorphic"))
private val contextualAnnotation = ClassId.topLevel(FqName("kotlinx.serialization.Contextual"))
internal val refDelegateIds = setOf(
    ClassId.topLevel(FqName("ru.hollowhorizon.hollowengine.common.scene.NodeRef")),
    ClassId.topLevel(FqName("ru.hollowhorizon.hollowengine.common.scene.ComponentRef")),
)
private val contextualTypes = setOf(
    "net.minecraft.nbt.Tag",
    "net.minecraft.nbt.CompoundTag",
    "net.minecraft.nbt.ListTag",
    "net.minecraft.nbt.StringTag",
    "net.minecraft.resources.ResourceLocation",
    "net.minecraft.core.BlockPos",
    "net.minecraft.world.phys.Vec3",
    "net.minecraft.network.chat.Component",
    "net.minecraft.world.item.ItemStack",
    "net.minecraft.world.level.block.state.BlockState",
    "org.joml.Matrix4f",
    "org.joml.Vector3d",
    "org.joml.Vector3f",
    "java.util.UUID",
    "kotlin.Number",
)
internal val scalars = setOf(
    "Boolean", "Byte", "Short", "Int", "Long", "Float", "Double", "Char", "String",
).mapTo(hashSetOf()) { "kotlin.$it" }
internal val lists = setOf("kotlin.collections.List", "kotlin.collections.MutableList")
internal val sets = setOf("kotlin.collections.Set", "kotlin.collections.MutableSet")
internal val maps = setOf("kotlin.collections.Map", "kotlin.collections.MutableMap")
private val mutableContainers =
    setOf("kotlin.collections.MutableList", "kotlin.collections.MutableSet", "kotlin.collections.MutableMap")

@OptIn(DirectDeclarationsAccess::class)
private object NodeSchemaChecker : FirScriptChecker(MppCheckerKind.Common) {
    context(context: CheckerContext, reporter: DiagnosticReporter)
    override fun check(declaration: FirScript) {
        if (context.containingFile?.name?.endsWith(".node.kts") != true) return
        for (field in declaration.declarations.filterIsInstance<FirProperty>()) {
            checkField(field, reporter, emptySet())
        }
    }
}

context(context: CheckerContext)
private fun checkField(field: FirProperty, reporter: DiagnosticReporter, stack: Set<ClassId>) {
    val symbol = field.symbol
    val policy = field.annotations.firstOrNull { annotation ->
        annotation.annotationTypeRef.coneType.classId in exposed
    }
    val problem = when {
        field.hasAnnotation(
            localField,
            context.session
        ) -> if (policy != null) "@Local conflicts with @Persistent and @Syncable" else return

        symbol.hasDelegate -> {
            val delegateClassId =
                field.delegate?.resolvedType?.classId ?: field.delegateFieldSymbol?.resolvedReturnType?.classId
            if (delegateClassId in refDelegateIds) return
            if (policy != null) "a schema field needs an initializer and a backing field" else return
        }

        !symbol.hasInitializer -> if (policy != null) "a schema field needs an initializer and a backing field" else return
        symbol.backingFieldSymbol?.hasAnnotation(
            jvmField,
            context.session
        ) == true -> "a schema property cannot expose its backing field"

        field.getter?.body != null || field.setter?.body != null -> "custom accessors require @Local"
        field.hasAnnotation(contextualAnnotation, context.session) || field.hasAnnotation(
            serializableAnnotation,
            context.session
        ) -> return

        else -> symbol.resolvedReturnType.ownershipProblem(context.session, stack) ?: return
    }
    val source = when {
        field.hasAnnotation(localField, context.session) -> policy?.source
        field.setter?.body != null -> field.setter?.source
        field.getter?.body != null -> field.getter?.source
        else -> field.returnTypeRef.source
    }
    reporter.reportOn(
        source ?: field.source,
        SchemaDiagnostics.UNSUPPORTED_FIELD,
        "Cannot manage component property '${symbol.name}': $problem"
    )
}

@OptIn(DirectDeclarationsAccess::class)
private object SchemaClassChecker : FirRegularClassChecker(MppCheckerKind.Common) {
    context(context: CheckerContext, reporter: DiagnosticReporter)
    override fun check(declaration: FirRegularClass) {
        if (declaration.classKind != ClassKind.CLASS || !declaration.symbol.hasSchema(context.session)) return
        if (!declaration.isData) {
            if (!declaration.symbol.isComponentSubtype(context.session)) return
            val constructor = declaration.symbol.primaryConstructorIfAny(context.session)
            if (constructor == null || constructor.valueParameterSymbols.any { !it.hasDefaultValue }) {
                reporter.reportOn(
                    constructor?.valueParameterSymbols?.firstOrNull { !it.hasDefaultValue }?.source
                        ?: declaration.source,
                    SchemaDiagnostics.UNSUPPORTED_FIELD,
                    "A registered component requires a primary constructor without mandatory arguments"
                )
            }
            for (field in declaration.declarations.filterIsInstance<FirProperty>()) {
                checkField(field, reporter, setOf(declaration.symbol.classId))
            }
            return
        }
        val fields = declaration.symbol.schemaParameters(context.session)
        val names = fields.mapTo(hashSetOf()) { it.name }
        declaration.processAllDeclarations(context.session) { member ->
            if (member is FirPropertySymbol && member.name in names && member.backingFieldSymbol?.hasAnnotation(
                    jvmField,
                    context.session
                ) == true
            ) {
                reporter.reportOn(
                    member.source,
                    SchemaDiagnostics.UNSUPPORTED_FIELD,
                    "Component property '${member.name}' cannot expose its backing field with @JvmField"
                )
            }
        }
        if (fields.none {
                it.isVar || it.resolvedReturnType.classId?.asSingleFqName()?.asString() in mutableContainers
            }) return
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

private fun FirRegularClassSymbol.isComponentSubtype(
    session: FirSession,
    visited: MutableSet<ClassId> = hashSetOf(),
): Boolean {
    if (!visited.add(classId)) return false
    for (superType in resolvedSuperTypes) {
        val superId = superType.classId ?: continue
        if (superId == componentBase) return true
        val superSymbol = superType.toRegularClassSymbol(session) ?: continue
        if (superSymbol.isComponentSubtype(session, visited)) return true
    }
    return false
}

private fun FirRegularClassSymbol.hasSchema(session: FirSession): Boolean = markerIds.any { hasAnnotation(it, session) }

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
    if (qualified in contextualTypes) return null
    if (symbol.hasAnnotation(serializableAnnotation, session) || symbol.hasAnnotation(polymorphicAnnotation, session)) {
        if (!symbol.hasSchema(session)) return null
    }
    if (!symbol.hasSchema(session) || !symbol.rawStatus.isData || symbol.classKind != ClassKind.CLASS) {
        return "$this needs a supported scalar, a standard collection, a @Serializable value, or a data class with @SchemaType"
    }
    if (symbol.classId in stack) return "$this makes the property schema recursive"
    return symbol.schemaParameters(session).firstNotNullOfOrNull { field ->
        field.resolvedReturnType.ownershipProblem(session, stack + symbol.classId)?.let { "${field.name}: $it" }
    }
}
