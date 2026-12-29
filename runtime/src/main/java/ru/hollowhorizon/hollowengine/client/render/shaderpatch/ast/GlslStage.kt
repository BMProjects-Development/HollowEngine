package ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast

import io.github.douira.glsl_transformer.ast.node.Identifier
import io.github.douira.glsl_transformer.ast.node.TranslationUnit
import io.github.douira.glsl_transformer.ast.node.declaration.*
import io.github.douira.glsl_transformer.ast.node.external_declaration.DeclarationExternalDeclaration
import io.github.douira.glsl_transformer.ast.node.external_declaration.ExtensionDirective
import io.github.douira.glsl_transformer.ast.node.external_declaration.FunctionDefinition
import io.github.douira.glsl_transformer.ast.node.type.qualifier.StorageQualifier
import io.github.douira.glsl_transformer.ast.node.type.struct.StructSpecifier
import io.github.douira.glsl_transformer.ast.print.ASTPrinter

/** Use BEFORE_GLOBALS for symbols referenced in host initializers. Modules may depend on host globals by default. */
enum class GlslPlacement { BEFORE_GLOBALS, BEFORE_FUNCTIONS, BEFORE_MAIN }

/** One preprocessed translation unit. All edits target the original tree until [print] seals the stage. */
class GlslStage private constructor(edits: GlslEdits) : GlslScope(edits, edits.unit) {
    private val symbols = edits.unit.globalNames().toMutableSet()
    private val definitions = edits.unit.children.filterIsInstance<FunctionDefinition>()
    val version: Int = edits.unit.versionStatement?.version?.number ?: 110

    fun functions(name: String? = null): List<GlslFunction> = definitions
        .filter { name == null || it.functionPrototype.name.name == name }
        .map { GlslFunction(edits, it) }

    fun function(name: String, parameterTypes: List<String>? = null): GlslFunction =
        functions(name).filter { parameterTypes == null || it.parameterTypes == parameterTypes }
            .unique("definition of $name")

    fun hasDeclaration(type: String, name: String): Boolean = edits.unit.children.any {
        val declaration = (it as? DeclarationExternalDeclaration)?.declaration as? TypeAndInitDeclaration
        declaration != null && declaration.members.any { member -> member.name.name == name } &&
                ASTPrinter.printCompact(declaration.type.typeSpecifier) == type
    }

    /** Extra fragment targets are safe only for hosts with a single, non-array output. */
    internal fun hasSingleOutput(name: String): Boolean {
        val outputs = edits.unit.children.filterIsInstance<DeclarationExternalDeclaration>().mapNotNull {
            val declaration = it.declaration as? TypeAndInitDeclaration ?: return@mapNotNull null
            declaration.takeIf { value ->
                value.type.typeQualifier?.parts?.any { part ->
                    part is StorageQualifier && part.storageType == StorageQualifier.StorageType.OUT
                } == true
            }
        }
        val output = outputs.singleOrNull()?.members?.singleOrNull() ?: return false
        return output.name.name == name && output.arraySpecifier == null
    }

    fun declare(
        source: String = "",
        placement: GlslPlacement = GlslPlacement.BEFORE_FUNCTIONS,
        configure: ShaderDirectives.() -> Unit,
    ) {
        val profile = edits.unit.versionStatement?.profile?.name?.lowercase()
        val module = ShaderPreprocessor.preprocess(source, ShaderVersion(version, profile), edits.preserveLineDirectives, configure)
        declare(module, placement)
    }

    fun declare(source: String, placement: GlslPlacement = GlslPlacement.BEFORE_FUNCTIONS) {
        val module = edits.parser.unit(source)
        require(module.versionStatement == null) { "A GLSL module cannot change the stage version" }
        require(module.children.isNotEmpty() && module.children.all {
            it is FunctionDefinition || it is DeclarationExternalDeclaration || it is ExtensionDirective
        }) { "Expected GLSL declarations and function definitions" }
        val names = module.globalNames()
        val conflict = names.firstOrNull { it in symbols }
        require(conflict == null) { "GLSL symbol '$conflict' is already declared" }
        edits.declare(module.children, placement)
        symbols += names
    }

    fun uniform(
        type: String,
        name: String,
        arraySize: Int? = null,
        placement: GlslPlacement = GlslPlacement.BEFORE_FUNCTIONS,
    ) {
        require(arraySize == null || arraySize > 0) { "Uniform array size must be positive" }
        binding("uniform", type, name, placement, arraySize)
    }

    fun vertexInput(type: String, name: String, placement: GlslPlacement = GlslPlacement.BEFORE_FUNCTIONS) =
        binding(if (version >= 130) "in" else "attribute", type, name, placement)

    fun varyingTo(fragment: GlslStage, type: String, name: String) {
        binding(if (version >= 130) "out" else "varying", type, name, GlslPlacement.BEFORE_FUNCTIONS)
        fragment.binding(if (fragment.version >= 130) "in" else "varying", type, name, GlslPlacement.BEFORE_FUNCTIONS)
    }

    private fun binding(qualifier: String, type: String, name: String, placement: GlslPlacement, arraySize: Int? = null) {
        Identifier.validateContents(type)
        Identifier.validateContents(name)
        val suffix = arraySize?.let { "[$it]" }.orEmpty()
        declare("$qualifier $type $name$suffix;", placement)
    }

    fun print(): String = edits.print()

    companion object {
        fun parse(source: String, preserveLineDirectives: Boolean = true): GlslStage =
            GlslStage(GlslEdits(source, preserveLineDirectives))
    }
}

private fun TranslationUnit.globalNames(): Set<String> = buildSet {
    for (node in children) {
        when (node) {
            is FunctionDefinition -> add(node.functionPrototype.name.name)
            is DeclarationExternalDeclaration -> when (val declaration = node.declaration) {
                is TypeAndInitDeclaration -> {
                    (declaration.type.typeSpecifier as? StructSpecifier)?.name?.let { add(it.name) }
                    declaration.members.forEach { add(it.name.name) }
                }
                is VariableDeclaration -> declaration.names.forEach { add(it.name) }
                is FunctionDeclaration -> add(declaration.functionPrototype.name.name)
                is InterfaceBlockDeclaration -> {
                    add(declaration.blockName.name)
                    val variable = declaration.variableName
                    if (variable != null) add(variable.name)
                    else declaration.structBody.members.forEach { member ->
                        member.declarators.forEach { add(it.name.name) }
                    }
                }
            }
        }
    }
}
