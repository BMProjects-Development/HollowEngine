package ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast

import io.github.douira.glsl_transformer.ast.node.abstract_node.ASTNode
import io.github.douira.glsl_transformer.ast.node.declaration.TypeAndInitDeclaration
import io.github.douira.glsl_transformer.ast.node.expression.Expression
import io.github.douira.glsl_transformer.ast.node.expression.LiteralExpression
import io.github.douira.glsl_transformer.ast.node.expression.ReferenceExpression
import io.github.douira.glsl_transformer.ast.node.expression.binary.AssignmentExpression
import io.github.douira.glsl_transformer.ast.node.expression.binary.GreaterThanExpression
import io.github.douira.glsl_transformer.ast.node.expression.binary.InequalityExpression
import io.github.douira.glsl_transformer.ast.node.expression.binary.MultiplicationExpression
import io.github.douira.glsl_transformer.ast.node.expression.unary.FunctionCallExpression
import io.github.douira.glsl_transformer.ast.node.expression.unary.GroupingExpression
import io.github.douira.glsl_transformer.ast.node.expression.unary.MemberAccessExpression
import io.github.douira.glsl_transformer.ast.node.external_declaration.FunctionDefinition
import io.github.douira.glsl_transformer.ast.node.statement.selection.SelectionStatement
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

    /** Right-hand sides of direct writes to the variable or a named member, excluding compound assignments. */
    fun assignmentValues(name: String, member: String? = null): List<GlslExpression> =
        edits.references[name].orEmpty().mapNotNull { reference ->
            if (!reference.hasAncestor(scope)) return@mapNotNull null
            val left = if (member == null) reference else {
                val access = reference.parent as? MemberAccessExpression ?: return@mapNotNull null
                if (access.member.name != member) return@mapNotNull null
                access
            }
            val assignment = left.parent as? AssignmentExpression ?: return@mapNotNull null
            if (assignment.left !== left) return@mapNotNull null
            GlslExpression(edits, assignment.right)
        }

    fun products(left: String, right: String): List<GlslExpression> = edits.references[left].orEmpty().mapNotNull { ref ->
        if (!ref.hasAncestor(scope)) return@mapNotNull null
        val product = ref.parent as? MultiplicationExpression ?: return@mapNotNull null
        if (product.left !== ref || (product.right as? ReferenceExpression)?.identifier?.name != right) return@mapNotNull null
        GlslExpression(edits, product)
    }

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

    /** Replace a complete entry point only when the patch owns that function. */
    fun body(code: String) = edits.body(definition, code)

    fun append(code: String) = edits.insert(definition.body, definition.body.statements.size, code)
}

open class GlslExpression internal constructor(
    edits: GlslEdits,
    internal val expression: Expression,
) : GlslScope(edits, expression) {
    val source: String get() = ASTPrinter.printCompact(expression)
    val referenceName: String?
        get() {
            val value = (expression as? GroupingExpression)?.operand ?: expression
            return (value as? ReferenceExpression)?.identifier?.name
        }

    fun isMember(variable: String, member: String): Boolean {
        val access = expression as? MemberAccessExpression ?: return false
        return access.member.name == member && (access.operand as? ReferenceExpression)?.identifier?.name == variable
    }

    fun isCall(name: String, arity: Int): Boolean {
        val call = expression as? FunctionCallExpression ?: return false
        return call.functionName?.name == name && call.parameters.size == arity
    }

    /** Match a product of simple references in order, allowing either grouping of matrix products. */
    fun isProduct(vararg factors: String): Boolean {
        var index = 0
        fun matches(value: Expression): Boolean = when (value) {
            is GroupingExpression -> matches(value.operand)
            is MultiplicationExpression -> matches(value.left) && matches(value.right)
            is ReferenceExpression -> factors.getOrNull(index++) == value.identifier.name
            else -> false
        }
        return matches(expression) && index == factors.size
    }

    fun isScaled(variable: String, factor: Double): Boolean {
        val product = expression as? MultiplicationExpression ?: return false
        val literal = product.right as? LiteralExpression ?: return false
        return (product.left as? ReferenceExpression)?.identifier?.name == variable &&
                literal.isFloatingPoint && literal.floating == factor
    }

    fun unequalTo(variable: String): GlslExpression? {
        val test = expression as? InequalityExpression ?: return null
        if ((test.left as? ReferenceExpression)?.identifier?.name != variable) return null
        return GlslExpression(edits, test.right)
    }

    /** Direct comparisons in enclosing true branches. Compound guards must be handled explicitly. */
    fun thresholds(): List<GlslThreshold> = buildList {
        var child: ASTNode = expression
        while (true) {
            val parent = child.parent ?: break
            if (parent is SelectionStatement && parent.ifTrue === child) {
                val test = parent.condition as? GreaterThanExpression
                val bound = test?.right as? LiteralExpression
                if (test != null && bound != null && bound.isFloatingPoint) {
                    add(GlslThreshold(GlslExpression(edits, test), GlslExpression(edits, test.left), bound.floating))
                }
            }
            child = parent
        }
    }

    fun replace(expression: String) = edits.replace(this.expression, expression)

    fun before(code: String) = edits.insertAtStatement(expression, code, after = false)
    fun after(code: String) = edits.insertAtStatement(expression, code, after = true)
}

class GlslThreshold internal constructor(val condition: GlslExpression, val value: GlslExpression, val minimum: Double)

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
