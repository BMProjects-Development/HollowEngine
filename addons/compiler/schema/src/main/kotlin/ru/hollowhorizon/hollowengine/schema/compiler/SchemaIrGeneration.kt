package ru.hollowhorizon.hollowengine.schema.compiler

import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.IrStatement
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.addField
import org.jetbrains.kotlin.ir.builders.declarations.addFunction
import org.jetbrains.kotlin.ir.builders.declarations.addValueParameter
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrThrowImpl
import org.jetbrains.kotlin.ir.symbols.IrFieldSymbol
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.ir.visitors.IrElementTransformerVoid
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.ir.visitors.transformChildrenVoid
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

@OptIn(UnsafeDuringIrConstructionAPI::class)
internal class SchemaIrGeneration : IrGenerationExtension {
    override fun generate(moduleFragment: IrModuleFragment, pluginContext: IrPluginContext) {
        val finder = pluginContext.finderForBuiltins()
        val access = finder.findClass(ClassId.topLevel(FqName("$API.schema.GeneratedAccess"))) ?: return
        val dataAccess = finder.findClass(ClassId.topLevel(FqName("$API.schema.GeneratedData")))!!
        val generator = AccessGenerator(pluginContext, access.owner, dataAccess.owner)
        val classes = mutableListOf<ComponentClass>()
        moduleFragment.acceptChildrenVoid(object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)

            override fun visitClass(declaration: IrClass) {
                val marked = markers.any { declaration.hasAnnotation(it) }
                if (declaration.kind == ClassKind.CLASS && (declaration.isNodeScript() ||
                        marked && (declaration.isData || declaration.isComponent()))) {
                    ComponentClass.inspect(declaration)?.let(classes::add)
                }
                declaration.acceptChildrenVoid(this)
            }
        })
        val fields = classes.flatMap { it.fields }.associateBy { it.field.symbol }
        generator.lowerFields(moduleFragment, fields)
        classes.forEach(generator::generate)
    }
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun IrClass.isComponent(): Boolean = superTypes.any {
    it.classFqName?.asString() == "ru.hollowhorizon.hollowengine.common.scene.Component"
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun IrClass.isNodeScript() = superTypes.any {
    it.classFqName?.asString() == "ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeScript"
}

private val local = FqName("$API.Local")
private val persistent = FqName("$API.Persistent")

private data class CellField(val property: IrProperty, val field: IrField, val index: Int, val valueType: IrType)

@OptIn(UnsafeDuringIrConstructionAPI::class)
private data class ComponentClass(
    val type: IrClass,
    val constructor: IrConstructor,
    val parameters: List<IrValueParameter>,
    val fields: List<CellField>,
) {
    companion object {
        fun inspect(type: IrClass): ComponentClass? {
            val constructor = type.primaryConstructor ?: type.constructors.singleOrNull() ?: return null
            val parameters = constructor.parameters.filter { it.kind == IrParameterKind.Regular }
            if (!type.isData) {
                val fields = type.properties.filter {
                    it.backingField != null && !it.isFakeOverride && !it.isDelegated && !it.hasAnnotation(local) &&
                        !it.name.isSpecial && it.backingField?.origin == IrDeclarationOrigin.PROPERTY_BACKING_FIELD
                }.mapIndexed { index, property ->
                    val field = checkNotNull(property.backingField)
                    CellField(property, field, index, field.type)
                }.toList()
                return ComponentClass(type, constructor, parameters, fields)
            }
            val byName = type.properties.associateBy { it.name }
            val fields = parameters.mapIndexed { index, parameter ->
                val property = byName.getValue(parameter.name)
                val field = requireNotNull(property.backingField)
                CellField(property, field, index, field.type)
            }
            return ComponentClass(type, constructor, parameters, fields)
        }
    }
}

private val syncable = FqName("$API.Syncable")
private val serialName = FqName("kotlinx.serialization.SerialName")
private val transient = FqName("kotlinx.serialization.Transient")
private const val SERIALIZATION_KEY = "org.jetbrains.kotlinx.serialization.compiler.fir.SerializationPluginKey"
private const val SERIALIZATION_ORIGIN = "KOTLINX_SERIALIZATION"

/** One indexed switch per operation. The serial key, not the switch index, is the stable identity. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
private class AccessGenerator(private val context: IrPluginContext, private val access: IrClass, private val dataAccess: IrClass) {
    private val bindingType = access.functions.single { it.name.asString() == "heBinding" }.returnType
    private val cellType = access.functions.single { it.name.asString() == "heValue" }.returnType
    private val cell = cellType.getClass()!!
    private val read = cell.symbol.getSimpleFunction("read")!!
    private val write = cell.symbol.getSimpleFunction("write")!!
    private val create = requireNotNull(cell.primaryConstructor).symbol
    private val exact = requireNotNull(cell.getPropertyGetter("exact"))
    private val bind = requireNotNull(cell.getPropertySetter("binding"))
    private val invalidIndex = context.finderForBuiltins()
        .findClass(ClassId.topLevel(FqName("java.lang.IndexOutOfBoundsException")))!!
        .owner.constructors.single { it.parameters.singleOrNull()?.type?.isInt() == true }.symbol

    private fun runtimeFunction(name: String): IrSimpleFunctionSymbol =
        context.finderForBuiltins().findFunctions(CallableId(FqName("$API.schema"), Name.identifier(name))).single()

    fun lowerFields(module: IrModuleFragment, fields: Map<IrFieldSymbol, CellField>) {
        val getters = fields.values.mapNotNull { storage ->
            storage.property.getter?.symbol?.let { it to storage }
        }.toMap()
        for (storage in fields.values) {
            storage.field.type = cellType
            storage.field.isFinal = true
        }
        module.transformChildrenVoid(object : IrElementTransformerVoid() {
            private var serializing = false
            private var constructor: IrConstructor? = null

            override fun visitSimpleFunction(declaration: IrSimpleFunction): IrStatement {
                val before = serializing
                val origin = declaration.origin as? IrDeclarationOrigin.GeneratedByPlugin
                serializing =
                    before || origin?.pluginId == SERIALIZATION_KEY || declaration.origin.name == SERIALIZATION_ORIGIN
                return try {
                    super.visitSimpleFunction(declaration)
                } finally {
                    serializing = before
                }
            }

            override fun visitField(declaration: IrField): IrStatement {
                super.visitField(declaration)
                val storage = fields[declaration.symbol] ?: return declaration
                declaration.initializer?.let { it.expression = newCell(storage, it.expression) }
                return declaration
            }

            override fun visitConstructor(declaration: IrConstructor): IrStatement {
                val before = constructor
                constructor = declaration
                return try {
                    super.visitConstructor(declaration)
                } finally {
                    constructor = before
                }
            }

            override fun visitGetField(expression: IrGetField): IrExpression {
                expression.transformChildrenVoid(this)
                val storage = fields[expression.symbol] ?: return expression
                return DeclarationIrBuilder(
                    context,
                    storage.field.symbol,
                    expression.startOffset,
                    expression.endOffset
                ).run {
                    val cell = irGetField(expression.receiver, storage.field)
                    if (!serializing && (storage.field.parent as? IrClass)?.isNodeScript() == true) {
                        irAs(irCall(read).apply { arguments[0] = cell }, storage.valueType)
                    } else rawValue(storage, cell)
                }
            }

            override fun visitCall(expression: IrCall): IrExpression {
                expression.transformChildrenVoid(this)
                if (!serializing) return expression
                val storage = getters[expression.symbol] ?: return expression
                return DeclarationIrBuilder(
                    context,
                    storage.field.symbol,
                    expression.startOffset,
                    expression.endOffset
                ).run {
                    rawValue(storage, irGetField(expression.dispatchReceiver, storage.field))
                }
            }

            override fun visitSetField(expression: IrSetField): IrExpression {
                expression.transformChildrenVoid(this)
                val storage = fields[expression.symbol] ?: return expression
                if (constructor?.parent === storage.field.parent) {
                    expression.value = newCell(storage, expression.value)
                    return expression
                }
                return DeclarationIrBuilder(
                    context,
                    storage.field.symbol,
                    expression.startOffset,
                    expression.endOffset
                ).run {
                    irCall(write).apply {
                        arguments[0] = irGetField(expression.receiver, storage.field)
                        arguments[1] = expression.value
                    }
                }
            }
        })
    }

    private fun newCell(storage: CellField, initial: IrExpression): IrExpression =
        DeclarationIrBuilder(context, storage.field.symbol, initial.startOffset, initial.endOffset).run {
            irCallConstructor(create, listOf(context.irBuiltIns.anyNType)).apply {
                arguments[0] = initial
                arguments[1] = irInt(storage.index)
                arguments[2] = irBoolean(storage.property.isVar)
            }
        }

    private fun IrBuilderWithScope.rawValue(storage: CellField, value: IrExpression): IrExpression =
        irAs(irCall(exact).apply { arguments[0] = value }, storage.valueType)

    fun generate(component: ComponentClass) {
        val (type, constructor, parameters, fields) = component
        val slot = type.addField("heSchemaBinding", bindingType)
        type.superTypes += if (type.isData) dataAccess.defaultType else access.defaultType

        type.implement("heBinding") { fn ->
            +irReturn(irGetField(fn.receiver(), slot))
        }
        type.implement("heBind") { fn ->
            +irSetField(fn.receiver(), slot, irGet(fn.parameters[1]))
            for (storage in fields) {
                +irCall(bind).apply {
                    arguments[0] = irGetField(fn.receiver(), storage.field)
                    arguments[1] = irGet(fn.parameters[1])
                }
            }
        }
        val describe = access.functions.single { it.name.asString() == "heDescribe" }
        val fieldsMethod = type.addFunction("heFields", context.irBuiltIns.unitType)
        fieldsMethod.parameters = emptyList()
        val sink = fieldsMethod.addValueParameter("sink", describe.parameters.last().type)
        type.implement("heDescribe") { fn ->
            +irCall(fieldsMethod.symbol).apply { arguments[0] = irGet(fn.parameters[1]) }
        }
        fieldsMethod.body = DeclarationIrBuilder(context, fieldsMethod.symbol).irBlockBody {
            val record = sink.type.getClass()!!.symbol.getSimpleFunction("field")!!
            fields.forEach { (prop, field, index) ->
                val key = prop.name.asString()
                val annotations = prop.annotations + field.annotations + parameters.firstOrNull { it.name == prop.name }?.annotations.orEmpty()
                val alias =
                    annotations.firstOrNull { it.isAnnotation(serialName) }?.arguments?.firstOrNull() as? IrConst
                val serial = alias?.value as? String ?: key
                val saved = annotations.none { it.isAnnotation(transient) }
                val sync = type.hasAnnotation(syncable) && saved || annotations.any { it.isAnnotation(syncable) }
                +irCall(record).apply {
                    arguments[0] = irGet(sink)
                    arguments[1] = irString(key)
                    arguments[2] = irString(serial)
                    arguments[3] = irBoolean(prop.isVar)
                    arguments[4] = irBoolean(saved)
                    arguments[5] = irBoolean(sync)
                    arguments[6] = irBoolean(annotations.any { it.isAnnotation(persistent) })
                    arguments[7] = if (type.isData) irNull() else irCall(runtimeFunction("fieldCodec")).apply {
                        typeArguments[0] = fields[index].valueType
                    }
                }
            }
        }
        type.implement("heValue") { fn ->
            +irReturn(switch(fn, fields.indices, cellType) { index ->
                irGetField(fn.receiver(), fields[index].field)
            })
        }
        if (type.isData) {
            generateSnapshot(component)
            type.implement("heCopy") { fn ->
                val source = fn.parameters[1]
                val get = source.type.getClass()!!.symbol.getSimpleFunction("value")!!
                val call = irCall(constructor.symbol)
                fields.forEach { (_, _, index, valueType) ->
                    call.arguments[index] = irAs(irCall(get).apply {
                        arguments[0] = irGet(source)
                        arguments[1] = irInt(index)
                    }, valueType)
                }
                +irReturn(call)
            }
        } else if (!type.isNodeScript()) {
            val factory = type.addFunction("heCreate", type.defaultType)
            factory.parameters = emptyList()
            factory.body = DeclarationIrBuilder(context, factory.symbol).irBlockBody {
                +irReturn(irCall(constructor.symbol))
            }
        }
        for ((property, field, _, valueType) in fields) {
            val getter = property.getter ?: continue
            getter.origin = IrDeclarationOrigin.DEFINED
            getter.body = DeclarationIrBuilder(context, getter.symbol).irBlockBody {
                +irReturn(irAs(irCall(read).apply {
                    arguments[0] = irGetField(getter.receiver(), field)
                }, valueType))
            }
            val setter = property.setter ?: continue
            setter.origin = IrDeclarationOrigin.DEFINED
            setter.body = DeclarationIrBuilder(context, setter.symbol).irBlockBody {
                +irCall(write).apply {
                    arguments[0] = irGetField(setter.receiver(), field)
                    arguments[1] = irGet(setter.parameters.last())
                }
            }
        }
    }

    private fun IrType?.snapshotKind(): String {
        val klass = this?.getClass() ?: return "dynamic"
        return when (klass.fqNameWhenAvailable?.asString()) {
            in scalars -> "scalar"
            in lists -> "list"
            in sets -> "set"
            in maps -> "map"
            else -> when {
                klass.kind == ClassKind.ENUM_CLASS -> "scalar"
                klass.isData && klass.kind == ClassKind.CLASS && markers.any { klass.hasAnnotation(it) } -> "nested"
                else -> "dynamic"
            }
        }
    }

    private fun IrBuilderWithScope.operation(type: IrType?): IrExpression {
        val factory = runtimeFunction(type.snapshotKind() + "Snapshot")
        val arguments = (type as? IrSimpleType)?.arguments.orEmpty()
        return irCall(factory).also { call ->
            for (index in call.arguments.indices) {
                call.arguments[index] = operation(arguments.getOrNull(index)?.typeOrNull)
            }
        }
    }

    private fun generateSnapshot(component: ComponentClass) {
        val (type, constructor, _, fields) = component
        type.implement("heSnapshot") { fn ->
            val mode = fn.parameters[1]
            fun method(name: String) = mode.type.getClass()!!.symbol.getSimpleFunction(name)!!
            val immutable = fields.all { !it.property.isVar && it.valueType.snapshotKind() == "scalar" }
            if (immutable) {
                +irIfThen(context.irBuiltIns.unitType, irCall(method("reuse")).apply {
                    arguments[0] = irGet(mode)
                    arguments[1] = fn.receiver()
                }, irReturn(fn.receiver()))
            }
            val result = irCall(constructor.symbol)
            for ((_, field, index, valueType) in fields) {
                val exactValue = irCall(exact).apply { arguments[0] = irGetField(fn.receiver(), field) }
                val value = when (val kind = valueType.snapshotKind()) {
                    "scalar" -> exactValue
                    "nested", "dynamic" -> irCall(method(kind)).apply {
                        arguments[0] = irGet(mode)
                        arguments[1] = exactValue
                    }
                    else -> {
                        val plan = operation(valueType)
                        val slot = type.addField("heSnapshot$index", plan.type).apply {
                            isStatic = true
                            isFinal = true
                            initializer = irExprBody(plan)
                        }
                        irCall(plan.type.getClass()!!.symbol.getSimpleFunction("copy")!!).apply {
                            arguments[0] = irGetField(null, slot)
                            arguments[1] = irGet(mode)
                            arguments[2] = exactValue
                        }
                    }
                }
                result.arguments[index] = irAs(value, valueType)
            }
            +irReturn(if (immutable) result else irCall(method("protect")).apply {
                arguments[0] = irGet(mode)
                arguments[1] = result
            })
        }
    }

    private fun IrClass.implement(name: String, build: IrBlockBodyBuilder.(IrSimpleFunction) -> Unit) {
        val method = access.functions.singleOrNull { it.name.asString() == name }
            ?: dataAccess.functions.single { it.name.asString() == name }
        val fn = addFunction(name, method.returnType)
        fn.overriddenSymbols = listOf(method.symbol)
        method.parameters.filter { it.kind == IrParameterKind.Regular }.forEach {
            fn.addValueParameter(it.name, it.type)
        }
        fn.body = DeclarationIrBuilder(context, fn.symbol).irBlockBody { build(fn) }
    }

    private fun IrBuilderWithScope.switch(
        fn: IrSimpleFunction, indices: Iterable<Int>, type: IrType, expression: (Int) -> IrExpression,
    ): IrExpression {
        val key = fn.parameters[1]
        val cases = indices.map { irBranch(irEquals(irGet(key), irInt(it)), expression(it)) }
        val error = irCallConstructor(invalidIndex, emptyList()).apply { arguments[0] = irGet(key) }
        val fail = IrThrowImpl(startOffset, endOffset, context.irBuiltIns.nothingType, error)
        return irWhen(type, cases + irElseBranch(fail))
    }

    private fun IrSimpleFunction.receiver() = dispatchReceiverParameter!!.let {
        DeclarationIrBuilder(context, symbol).irGet(it)
    }
}
