package ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast

import io.github.douira.glsl_transformer.ast.node.declaration.TypeAndInitDeclaration
import io.github.douira.glsl_transformer.ast.node.expression.binary.AdditionAssignmentExpression
import io.github.douira.glsl_transformer.ast.node.expression.binary.AssignmentExpression
import io.github.douira.glsl_transformer.ast.node.external_declaration.DeclarationExternalDeclaration
import io.github.douira.glsl_transformer.ast.node.statement.CompoundStatement
import io.github.douira.glsl_transformer.ast.node.statement.Statement
import io.github.douira.glsl_transformer.ast.node.statement.selection.SelectionStatement
import io.github.douira.glsl_transformer.ast.node.statement.terminal.DeclarationStatement
import io.github.douira.glsl_transformer.ast.node.statement.terminal.ExpressionStatement
import io.github.douira.glsl_transformer.ast.node.type.initializer.ExpressionInitializer

/** A direct statement of a compound block. Its siblings refer to the unmodified host. */
class GlslStatement internal constructor(edits: GlslEdits, private val node: Statement) : GlslScope(edits, node) {
    private val declaration get() = (node as? DeclarationStatement)?.declaration as? TypeAndInitDeclaration
    val declarations get() = declaration?.members?.map { it.name.name }.orEmpty()
    val condition get() = (node as? SelectionStatement)?.condition?.let { GlslExpression(edits, it) }
    val trueBranch get() = (node as? SelectionStatement)?.ifTrue?.let { GlslStatement(edits, it) }
    val hasElse get() = (node as? SelectionStatement)?.ifFalse != null

    fun initializer(name: String): GlslExpression {
        val member = declaration?.members?.singleOrNull { it.name.name == name }
        val value = member?.initializer as? ExpressionInitializer ?: error("Expected initializer for $name")
        return GlslExpression(edits, value.expression)
    }

    fun addend(name: String, member: String? = null): GlslExpression? {
        val sum = (node as? ExpressionStatement)?.expression as? AdditionAssignmentExpression ?: return null
        val target = GlslExpression(edits, sum.left)
        if (member == null && target.referenceName != name || member != null && !target.isMember(name, member)) return null
        return GlslExpression(edits, sum.right)
    }

    fun contains(expression: GlslExpression) = expression.expression.hasAncestor(node)

    fun remove() {
        val scope = node.parent
        require(scope is CompoundStatement) { "Only independent block statements can be removed" }
        edits.retire(scope, declarations)
        edits.remove(node)
    }
}

val GlslExpression.statement: GlslStatement
    get() = GlslStatement(edits, requireNotNull(expression.getAncestor(Statement::class.java)))

val GlslExpression.blockStatements: List<GlslStatement>
    get() = requireNotNull(expression.getAncestor(CompoundStatement::class.java)).statements.map { GlslStatement(edits, it) }

/** Includes enclosing blocks, excluding siblings and declarations after the expression. */
internal fun GlslExpression.visibleLocals(): Set<String> = buildSet {
    var child = expression.parent
    while (child != null) {
        val scope = child.parent
        if (scope is CompoundStatement) {
            for (statement in scope.statements) {
                if (statement === child) break
                val declaration = (statement as? DeclarationStatement)?.declaration as? TypeAndInitDeclaration ?: continue
                declaration.members.mapTo(this) { it.name.name }
            }
        }
        child = scope
    }
}

fun GlslExpression.removeAssignment() {
    val assignment = expression.parent as? AssignmentExpression
    require(assignment != null && assignment.right === expression && assignment.parent is ExpressionStatement) {
        "Expected the right side of a standalone assignment"
    }
    statement.remove()
}

fun GlslStage.globalInitializer(name: String): GlslExpression {
    val values = edits.unit.children.filterIsInstance<DeclarationExternalDeclaration>().mapNotNull { node ->
        val declaration = node.declaration as? TypeAndInitDeclaration ?: return@mapNotNull null
        val member = declaration.members.singleOrNull { it.name.name == name } ?: return@mapNotNull null
        val value = member.initializer as? ExpressionInitializer ?: return@mapNotNull null
        GlslExpression(edits, value.expression)
    }
    return values.unique("global initializer for $name")
}

/** Remove stage inputs or outputs together. Any surviving reference rejects the patch. */
fun GlslStage.removeInterface(vararg names: String) {
    val pending = names.toMutableSet()
    for (node in edits.unit.children.filterIsInstance<DeclarationExternalDeclaration>()) {
        val declaration = node.declaration as? TypeAndInitDeclaration ?: continue
        val selected = declaration.members.filter { it.name.name in names }
        if (selected.isEmpty()) continue
        for (member in selected) {
            require(member.initializer == null && pending.remove(member.name.name)) { "Conflicting interface declaration" }
        }
        if (selected.size == declaration.members.size) edits.remove(node) else selected.forEach(edits::remove)
    }
    require(pending.isEmpty()) { "Missing interface declarations: $pending" }
    edits.retire(edits.unit, names.asList())
}
