package ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast

import io.github.douira.glsl_transformer.ast.node.abstract_node.ASTNode
import io.github.douira.glsl_transformer.ast.node.declaration.TypeAndInitDeclaration
import io.github.douira.glsl_transformer.ast.node.expression.Expression
import io.github.douira.glsl_transformer.ast.node.expression.ReferenceExpression
import io.github.douira.glsl_transformer.ast.node.expression.unary.FunctionCallExpression
import io.github.douira.glsl_transformer.ast.node.expression.unary.GroupingExpression
import io.github.douira.glsl_transformer.ast.node.external_declaration.FunctionDefinition
import io.github.douira.glsl_transformer.ast.node.statement.terminal.DeclarationStatement
import io.github.douira.glsl_transformer.ast.node.type.initializer.ExpressionInitializer
import io.github.douira.glsl_transformer.ast.print.ASTPrinter

/** Queries visit the original syntax in source order. Names are syntactic, without overload resolution. */
abstract class GlslScope internal constructor(
    internal val edits: GlslEdits,
    private val scope: ASTNode,
) {
    fun calls(name: String? = null): List<GlslCall> = edits.calls.mapNotNull { call ->
        if (call.hasAncestor(scope) && (name == null || call.functionName?.name == name)) {
            GlslCall(edits, call)
        } else null
    }

    fun call(name: String, arity: Int? = null): GlslCall =
        calls(name).filter { arity == null || it.arguments.size == arity }.unique("call to $name")

    fun references(name: String): List<GlslExpression> = edits.references[name].orEmpty()
        .filter { it.hasAncestor(scope) }
        .map { GlslExpression(edits, it) }

    fun replaceReferences(name: String, expression: String): Int {
        val references = references(name)
        references.forEach { it.replace(expression) }
        return references.size
    }
}

class GlslFunction internal constructor(
    edits: GlslEdits,
    private val definition: FunctionDefinition,
) : GlslScope(edits, definition.body) {
    private val prototype = definition.functionPrototype
    private val parameters = prototype.parameters.let {
        val single = it.singleOrNull()
        if (single != null && single.name == null && ASTPrinter.printCompact(single.type.typeSpecifier) == "void") emptyList()
        else it
    }
    val name: String get() = prototype.name.name
    val returnType: String get() = ASTPrinter.printCompact(prototype.returnType.typeSpecifier)
    val parameterNames: List<String> get() = parameters.map { it.name?.name.orEmpty() }
    val parameterTypes: List<String>
        get() = parameters.map {
            ASTPrinter.printCompact(it.type.typeSpecifier) + (it.arraySpecifier?.let(ASTPrinter::printCompact) ?: "")
        }

    fun localInitializers(name: String): List<GlslExpression> = buildList {
        for (statement in definition.body.statements) {
            val declaration = (statement as? DeclarationStatement)?.declaration as? TypeAndInitDeclaration ?: continue
            for (member in declaration.members) {
                if (member.name.name != name) continue
                val value = member.initializer as? ExpressionInitializer ?: continue
                add(GlslExpression(edits, value.expression))
            }
        }
    }

    fun prepend(code: String) = edits.insert(definition.body, 0, code)

    fun append(code: String) = edits.insert(definition.body, definition.body.statements.size, code)
}

open class GlslExpression internal constructor(
    edits: GlslEdits,
    private val expression: Expression,
) : GlslScope(edits, expression) {
    val source: String get() = ASTPrinter.printCompact(expression)
    val referenceName: String?
        get() {
            val value = (expression as? GroupingExpression)?.operand ?: expression
            return (value as? ReferenceExpression)?.identifier?.name
        }

    fun replace(expression: String) = edits.replace(this.expression, expression)

    fun before(code: String) = edits.insertAtStatement(expression, code, after = false)
    fun after(code: String) = edits.insertAtStatement(expression, code, after = true)
}

class GlslCall internal constructor(
    edits: GlslEdits,
    private val call: FunctionCallExpression,
) : GlslExpression(edits, call) {
    val name: String get() = call.functionName.name
    val arguments: List<GlslExpression> get() = call.parameters.map { GlslExpression(edits, it) }
}

internal fun <T> List<T>.unique(description: String): T {
    require(size == 1) { "Expected one $description, found $size" }
    return single()
}
