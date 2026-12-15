package ru.hollowhorizon.hollowengine.schema.compiler

import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.IrStatement
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.addField
import org.jetbrains.kotlin.ir.builders.declarations.buildFun
import org.jetbrains.kotlin.ir.builders.declarations.addFunction
import org.jetbrains.kotlin.ir.builders.declarations.addValueParameter
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrThrowImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrFunctionExpressionImpl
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
        val configAccess = finder.findClass(ClassId.topLevel(FqName("$API.schema.GeneratedComponentConfig")))!!
        val dataAccess = finder.findClass(ClassId.topLevel(FqName("$API.schema.GeneratedData")))!!
        val persistence = finder.findClass(ClassId.topLevel(FqName("$API.schema.CustomPersistence")))
        val sceneAddressType = finder.findClass(ClassId.topLevel(FqName("ru.hollowhorizon.hollowengine.common.scene.SceneAddress")))
            ?.owner?.defaultType?.makeNullable()
        val generator = AccessGenerator(pluginContext, access.owner, configAccess.owner, dataAccess.owner, sceneAddressType)
        val classes = mutableListOf<ComponentClass>()
        val modifiers = ModifierSchemas(pluginContext.diagnosticReporter)
        moduleFragment.acceptChildrenVoid(object : IrVisitorVoid() {
            private lateinit var file: IrFile

            override fun visitFile(declaration: IrFile) {
                file = declaration
                declaration.acceptChildrenVoid(this)
            }

            override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)

            override fun visitCall(expression: IrCall) {
                modifiers.collect(expression, file)
                expression.acceptChildrenVoid(this)
            }

            override fun visitClass(declaration: IrClass) {
                if (persistence != null && declaration.functions.any { !it.isFakeOverride && it.overridesPersistenceHook() } &&
                    declaration.superTypes.none { it.classOrNull == persistence }
                ) {
                    declaration.superTypes += persistence.defaultType
                }
                val marked = markers.any { declaration.hasAnnotation(it) }
                if (declaration.kind == ClassKind.CLASS && (declaration.isNodeScript() ||
                        marked && (declaration.isData || declaration.isComponent()))) {
                    ComponentClass.inspect(declaration, sceneAddressType)?.let(classes::add)
                }
                declaration.acceptChildrenVoid(this)
            }
        })
        val fields = classes.flatMap { it.fields }.filterNot { it.isRef }.associateBy { it.field.symbol }
        generator.lowerFields(moduleFragment, fields)
        classes.forEach { component ->
            val extra = modifiers.fieldsFor(component.type, component.fields.isNotEmpty())
            if (extra.isEmpty()) generator.generate(component)
            else {
                generator.generate(component.copy(fields = extra.mapIndexed { index, field ->
                    SchemaProperty(null, field, index, field.type)
                }))
            }
        }
        modifiers.checkRegistrations()
    }
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun IrSimpleFunction.overridesPersistenceHook(): Boolean {
    if (name.asString() != "onSave" && name.asString() != "onLoad") return false
    return overriddenSymbols.any {
        it.owner.parentAsClass.fqNameWhenAvailable?.asString() == COMPONENT_FQ || it.owner.overridesPersistenceHook()
    }
}

private const val COMPONENT_FQ = "ru.hollowhorizon.hollowengine.common.scene.Component"
private const val NODE_SCRIPT_FQ = "ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeScript"
private val refDelegateFqs = setOf(
    "ru.hollowhorizon.hollowengine.common.scene.NodeRef",
    "ru.hollowhorizon.hollowengine.common.scene.ComponentRef",
)

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun IrClass.isComponent(): Boolean {
    var current: IrClass? = this
    while (current != null) {
        val next = current.superTypes.firstNotNullOfOrNull { type ->
            val cls = type.getClass()
            if (cls != null && cls.kind == ClassKind.CLASS) cls else null
        } ?: return false
        val fq = next.fqNameWhenAvailable?.asString()
        if (fq == COMPONENT_FQ) return true
        if (fq == "kotlin.Any") return false
        current = next
    }
    return false
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun IrClass.isNodeScript() = superTypes.any {
    it.classFqName?.asString() == NODE_SCRIPT_FQ
}

private val local = FqName("$API.Local")
private val persistent = FqName("$API.Persistent")

private data class SchemaProperty(
    val property: IrProperty?,
    val field: IrField,
    val index: Int,
    val valueType: IrType,
    val isRef: Boolean = false,
)

@OptIn(UnsafeDuringIrConstructionAPI::class)
private data class ComponentClass(
    val type: IrClass,
    val constructor: IrConstructor,
    val parameters: List<IrValueParameter>,
    val fields: List<SchemaProperty>,
) {
    companion object {
        fun inspect(type: IrClass, sceneAddressNullable: IrType?): ComponentClass? {
            val constructor = type.primaryConstructor ?: type.constructors.singleOrNull() ?: return null
            val parameters = constructor.parameters.filter { it.kind == IrParameterKind.Regular }
            if (!type.isData) {
                val chain = mutableListOf<IrClass>()
                var cursor: IrClass? = type
                while (cursor != null) {
                    val fq = cursor.fqNameWhenAvailable?.asString()
                    if (fq == COMPONENT_FQ || fq == NODE_SCRIPT_FQ || fq == "kotlin.Any") break
                    chain.add(cursor)
                    cursor = cursor.superTypes.firstNotNullOfOrNull { superType ->
                        superType.getClass()?.takeIf { it.kind == ClassKind.CLASS }
                    }
                }
                val byName = linkedMapOf<Name, Pair<IrProperty, Boolean>>()
                for (cls in chain.asReversed()) {
                    for (prop in cls.properties) {
                        val field = prop.backingField ?: continue
                        if (prop.isFakeOverride || prop.hasAnnotation(local) || prop.name.isSpecial ||
                            prop.origin == IrDeclarationOrigin.SCRIPT_RESULT_PROPERTY
                        ) continue
                        if (prop.isDelegated) {
                            if (sceneAddressNullable != null && field.type.classFqName?.asString() in refDelegateFqs) {
                                byName[prop.name] = prop to true
                            }
                            continue
                        }
                        if (field.origin == IrDeclarationOrigin.PROPERTY_BACKING_FIELD) {
                            byName[prop.name] = prop to false
                        }
                    }
                }
                val fields = byName.values.mapIndexed { index, (property, isRef) ->
                    val field = checkNotNull(property.backingField)
                    val valueType = if (isRef) checkNotNull(sceneAddressNullable) else field.type
                    SchemaProperty(property, field, index, valueType, isRef)
                }
                return ComponentClass(type, constructor, parameters, fields)
            }
            val byName = type.properties.associateBy { it.name }
            val fields = parameters.mapIndexed { index, parameter ->
                val property = byName.getValue(parameter.name)
                val field = requireNotNull(property.backingField)
                SchemaProperty(property, field, index, field.type)
            }
            return ComponentClass(type, constructor, parameters, fields)
        }
    }
}

private val syncable = FqName("$API.Syncable")
private val serialName = FqName("kotlinx.serialization.SerialName")
private val hidden = FqName("ru.hollowhorizon.hollowengine.common.attachments.editor.EditorHidden")
private val notAnimated = FqName("ru.hollowhorizon.hollowengine.common.attachments.editor.EditorNotAnimated")
private val transient = FqName("kotlinx.serialization.Transient")

/** One indexed switch per operation. The serial key, not the switch index, is the stable identity. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
private class AccessGenerator(
    private val context: IrPluginContext,
    private val access: IrClass,
    private val configAccess: IrClass,
    private val dataAccess: IrClass,
    private val sceneAddressNullable: IrType?,
) {
    private val bindingType = access.functions.single { it.name.asString() == "heBinding" }.returnType
    private val write = access.functions.single { it.name.asString() == "heAssign" }.symbol
    private val invalidIndex = context.finderForBuiltins()
        .findClass(ClassId.topLevel(FqName("java.lang.IndexOutOfBoundsException")))!!
        .owner.constructors.single { it.parameters.singleOrNull()?.type?.isInt() == true }.symbol

    private fun runtimeFunction(name: String): IrSimpleFunctionSymbol =
        context.finderForBuiltins().findFunctions(CallableId(FqName("$API.schema"), Name.identifier(name))).single()

    fun lowerFields(module: IrModuleFragment, fields: Map<IrFieldSymbol, SchemaProperty>) {
        module.transformChildrenVoid(object : IrElementTransformerVoid() {
            private var constructor: IrConstructor? = null

            override fun visitConstructor(declaration: IrConstructor): IrStatement {
                val before = constructor
                constructor = declaration
                return try {
                    super.visitConstructor(declaration)
                } finally {
                    constructor = before
                }
            }

            override fun visitSetField(expression: IrSetField): IrExpression {
                expression.transformChildrenVoid(this)
                val storage = fields[expression.symbol] ?: return expression
                if (constructor?.parent === storage.field.parent) return expression
                return DeclarationIrBuilder(context, storage.field.symbol, expression.startOffset, expression.endOffset).run {
                    val receiver = expression.receiver
                    if (receiver != null && receiver.type.getClass()?.superTypes?.none { it == access.defaultType } == true) {
                        irCall(write).apply {
                            arguments[0] = irAs(receiver, access.defaultType)
                            arguments[1] = irInt(storage.index)
                            arguments[2] = expression.value
                        }
                    } else {
                        irCall(write).apply {
                            arguments[0] = receiver
                            arguments[1] = irInt(storage.index)
                            arguments[2] = expression.value
                        }
                    }
                }
            }
        })
    }

    fun generate(component: ComponentClass) {
        val (type, constructor, parameters, fields) = component
        for (schemaProp in fields) {
            if (schemaProp.field.parent !== type && schemaProp.field.fileOrNull != null) {
                schemaProp.field.visibility = DescriptorVisibilities.PROTECTED
            }
        }
        val slot = type.addField("heSchemaBinding", bindingType)
        type.superTypes += when {
            type.isData -> dataAccess.defaultType
            type.isNodeScript() -> access.defaultType
            else -> configAccess.defaultType
        }

        type.implement("heBinding") { fn ->
            +irReturn(irGetField(fn.receiver(), slot))
        }
        type.implement("heBind") { fn ->
            +irSetField(fn.receiver(), slot, irGet(fn.parameters[1]))
            for (schemaProp in fields) {
                if (!schemaProp.isRef) continue
                val refClass = schemaProp.field.type.getClass() ?: continue
                val bindIndex = refClass.functions.single { it.name.asString() == "bindIndex" }.symbol
                +irCall(bindIndex).apply {
                    arguments[0] = irGetField(fn.receiver(), schemaProp.field)
                    arguments[1] = irInt(schemaProp.index)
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
        val configuration = mutableListOf<Int>()
        fieldsMethod.body = DeclarationIrBuilder(context, fieldsMethod.symbol).irBlockBody {
            val builder = sink.type.getClass()!!.symbol
            val syncAll = type.hasAnnotation(syncable)
            val retain = type.hasAnnotation(persistent)
            if (syncAll || retain) {
                +irCall(builder.getSimpleFunction("component")!!).apply {
                    arguments[0] = irGet(sink)
                    arguments[1] = irBoolean(retain)
                    arguments[2] = irBoolean(syncAll)
                }
            }
            val record = builder.getSimpleFunction("field")!!
            fields.forEach { (prop, field, index) ->
                val key = (prop?.name ?: field.name).asString()
                val annotations = prop?.annotations.orEmpty() + field.annotations +
                    parameters.firstOrNull { it.name == prop?.name }?.annotations.orEmpty()
                val alias =
                    annotations.firstOrNull { it.isAnnotation(serialName) }?.arguments?.firstOrNull() as? IrConst
                val serial = alias?.value as? String ?: key
                val saved = annotations.none { it.isAnnotation(transient) }
                if (saved) configuration += index
                val sync = syncAll && saved || annotations.any { it.isAnnotation(syncable) }
                +irCall(record).apply {
                    arguments[0] = irGet(sink)
                    arguments[1] = irString(key)
                    arguments[2] = irString(serial)
                    arguments[3] = irBoolean(prop?.isVar ?: true)
                    arguments[4] = irBoolean(saved)
                    arguments[5] = irBoolean(sync)
                    arguments[6] = irBoolean(annotations.any { it.isAnnotation(persistent) })
                    arguments[8] = irBoolean(saved && annotations.none { it.isAnnotation(hidden) || it.isAnnotation(notAnimated) })
                    arguments[7] = if (type.isData) irNull() else irCall(runtimeFunction("fieldCodec")).apply {
                        typeArguments[0] = fields[index].valueType
                    }
                }
            }
        }
        type.implement("heRead") { fn ->
            +irReturn(switch(fn, fields.indices, fn.returnType) { index ->
                val schemaProp = fields[index]
                if (schemaProp.isRef) {
                    val refClass = schemaProp.field.type.getClass()!!
                    val addressGetter = refClass.properties.single { it.name.asString() == "address" }.getter!!.symbol
                    irImplicitCast(
                        irCall(addressGetter).apply { arguments[0] = irGetField(fn.receiver(), schemaProp.field) },
                        fn.returnType,
                    )
                } else {
                    irImplicitCast(irGetField(fn.receiver(), schemaProp.field), fn.returnType)
                }
            })
        }
        type.implement("heCopyField") { fn ->
            +irReturn(switch(fn, fields.indices, fn.returnType) { index ->
                copyValue(fields[index].valueType, irGet(fn.parameters[2]))
            })
        }
        val containers = fields.filter { it.valueType.classFqName?.asString() in collectionTypes }
        if (containers.isNotEmpty()) type.implement("heCopyElement") { fn ->
            +irReturn(switch(fn, containers.map { it.index }, fn.returnType) { index ->
                var element = fields[index].valueType
                while (element.classFqName?.asString() in collectionTypes) {
                    element = (element as IrSimpleType).arguments.last().typeOrNull!!
                }
                copyValue(element, irGet(fn.parameters[2]))
            })
        }
        type.implement("heWrite") { fn ->
            +switch(fn, fields.indices, fn.returnType) { index ->
                val schemaProp = fields[index]
                if (schemaProp.isRef) {
                    val refClass = schemaProp.field.type.getClass()!!
                    val applyAddress = refClass.functions.single { it.name.asString() == "applyAddress" }.symbol
                    irCall(applyAddress).apply {
                        arguments[0] = irGetField(fn.receiver(), schemaProp.field)
                        arguments[1] = irAs(irGet(fn.parameters[2]), checkNotNull(sceneAddressNullable))
                    }
                } else {
                    val field = schemaProp.field
                    field.isFinal = false
                    irSetField(fn.receiver(), field, irAs(irGet(fn.parameters[2]), field.type))
                }
            }
        }
        if (type.isData) {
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
            type.implement("heCopyConfig") { fn ->
                val copy = irTemporary(irCall(factory.symbol))
                val read = access.symbol.getSimpleFunction("heRead")!!
                val writeField = access.symbol.getSimpleFunction("heWrite")!!
                for (index in configuration) {
                    val value = irCall(read).apply {
                        arguments[0] = fn.receiver()
                        arguments[1] = irInt(index)
                    }
                    +irCall(writeField).apply {
                        arguments[0] = irGet(copy)
                        arguments[1] = irInt(index)
                        arguments[2] = irCall(access.symbol.getSimpleFunction("heCopyField")!!).apply {
                            arguments[0] = fn.receiver()
                            arguments[1] = irInt(index)
                            arguments[2] = value
                        }
                    }
                }
                +irReturn(irGet(copy))
            }
        }
        for (schemaProp in fields) {
            if (schemaProp.isRef) continue
            val (property, field) = schemaProp
            if (property == null || property.fileOrNull == null) continue
            property.setter?.origin = IrDeclarationOrigin.DEFINED
            val getter = property.getter ?: continue
            if (field.type.isScalar() || field.type.classFqName?.asString() in collectionTypes) continue
            getter.origin = IrDeclarationOrigin.DEFINED
            getter.body = DeclarationIrBuilder(context, getter.symbol).irBlockBody {
                +irReturn(irAs(irCall(runtimeFunction("readFieldValue")).apply {
                    arguments[0] = getter.receiver()
                    arguments[1] = irInt(schemaProp.index)
                    arguments[2] = irGetField(getter.receiver(), field)
                }, field.type))
            }
        }
    }

    private fun IrType.isScalar() =
        classFqName?.asString() in scalars || getClass()?.kind == ClassKind.ENUM_CLASS

    private fun IrBuilderWithScope.copyValue(type: IrType, value: IrExpression): IrExpression {
        if (type.isScalar() || type.classFqName?.asString() in immutableTypes) return value
        val name = type.classFqName?.asString()
        val helper = when (name) {
            in lists -> "copySchemaList"
            in sets -> "copySchemaSet"
            in maps -> "copySchemaMap"
            else -> fieldCopies[name] ?: "copySchemaObject"
        }
        val call = irCall(runtimeFunction(helper))
        call.arguments[0] = irAs(value, call.symbol.owner.parameters.first().type)
        if (call.arguments.size == 2) {
            val element = (type as IrSimpleType).arguments.last().typeOrNull!!
            val lambda = context.irFactory.buildFun {
                this.name = Name.special("<anonymous>")
                origin = IrDeclarationOrigin.LOCAL_FUNCTION_FOR_LAMBDA
                visibility = DescriptorVisibilities.LOCAL
                returnType = context.irBuiltIns.anyNType
            }.apply {
                parent = scope.getLocalDeclarationParent()
                val item = addValueParameter("item", context.irBuiltIns.anyNType)
                body = DeclarationIrBuilder(context, symbol).irBlockBody {
                    +irReturn(copyValue(element, irGet(item)))
                }
            }
            call.arguments[1] = IrFunctionExpressionImpl(
                startOffset, endOffset, call.symbol.owner.parameters.last().type, lambda, IrStatementOrigin.LAMBDA,
            )
        }
        return call
    }

    private fun IrClass.implement(name: String, build: IrBlockBodyBuilder.(IrSimpleFunction) -> Unit) {
        val method = access.functions.singleOrNull { it.name.asString() == name }
            ?: configAccess.functions.singleOrNull { it.name.asString() == name }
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
