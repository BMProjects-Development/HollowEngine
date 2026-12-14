package ru.hollowhorizon.hollowengine.schema.compiler

import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.IrDiagnosticReporter
import org.jetbrains.kotlin.ir.builders.declarations.addField
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrField
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrVararg
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*

/** Extract the concrete T from each style getter before the vararg erases it to UiStyleProp<*>. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal class ModifierSchemas(private val reporter: IrDiagnosticReporter) {
    private val registrations = mutableMapOf<IrClass, Map<String, IrType>>()

    private fun IrSimpleFunction.isRegistration(): Boolean =
        fqNameWhenAvailable?.asString() == "ru.hollowhorizon.hollowengine.client.ui.scene.ModifierBindings.registerModifier" ||
            overriddenSymbols.any { it.owner.isRegistration() }

    fun collect(call: IrCall, file: IrFile) {
        val function = call.symbol.owner
        if (function.name.asString() != "registerModifier" || !function.isRegistration()) return
        fun error(message: String) = reporter.at(call, file).report(SchemaDiagnostics.UNSUPPORTED_FIELD, message)
        val owner = call.typeArguments.singleOrNull()?.getClass() ?: return error("Expected a concrete modifier class")
        if (owner.fileOrNull != file) return error("Register ${owner.name} in the same file as its component class")
        if (owner in registrations) return error("Duplicate modifier registration for ${owner.name}")
        val fields = linkedMapOf<String, IrType>()
        registrations[owner] = fields
        val props = call.arguments.last() as? IrVararg
        if (props == null || props.elements.isEmpty()) return error("Expected explicit style properties for ${owner.name}")
        for (element in props.elements) {
            val getter = (element as? IrCall)?.symbol?.owner
            val property = getter?.correspondingPropertySymbol?.owner
                ?: return error("Use a direct style property in the registration of ${owner.name}")
            val key = property.name.asString().replaceFirstChar { it.lowercaseChar() }
            val type = (getter.returnType as? IrSimpleType)?.arguments?.singleOrNull()?.typeOrNull
            if (type == null || !supported(type))
                return error("Unsupported modifier field ${owner.name}.$key. Use a serializable schema value.")
            if (fields.put(key, type.makeNullable()) != null) return error("Duplicate modifier field ${owner.name}.$key")
        }
    }

    private fun supported(type: IrType): Boolean {
        val klass = type.getClass() ?: return false
        val fq = klass.fqNameWhenAvailable?.asString()
        if (fq in scalars || klass.kind == ClassKind.ENUM_CLASS || fq in immutableTypes || fq in fieldCopies) return true
        if (fq in collectionTypes) return (type as IrSimpleType).arguments.all { it.typeOrNull?.let(::supported) == true }
        return klass.isSubtypeOfSchemaValue()
    }

    private fun IrClass.isSubtypeOfSchemaValue(): Boolean =
        fqNameWhenAvailable?.asString() == "$API.schema.SchemaCopyable" ||
            superTypes.any { it.getClass()?.isSubtypeOfSchemaValue() == true }

    fun fieldsFor(owner: IrClass, hasFields: Boolean): List<IrField> {
        val fields = registrations.remove(owner)
        if (fields == null) {
            if (owner.superTypes.any { it.classFqName?.asString() == "ru.hollowhorizon.hollowengine.common.ui.scene.UiStyleModifier" }) {
                reporter.at(owner).report(SchemaDiagnostics.UNSUPPORTED_FIELD, "Missing registerModifier<${owner.name}>")
            }
            return emptyList()
        }
        if (hasFields) {
            reporter.at(owner).report(SchemaDiagnostics.UNSUPPORTED_FIELD, "A style modifier cannot redeclare schema fields")
            return emptyList()
        }
        return fields.map { (key, type) ->
            owner.addField(key, type, DescriptorVisibilities.PRIVATE)
        }
    }

    fun checkRegistrations() {
        for (owner in registrations.keys) {
            reporter.at(owner).report(SchemaDiagnostics.UNSUPPORTED_FIELD, "Mark ${owner.name} with @Registerable")
        }
    }
}
