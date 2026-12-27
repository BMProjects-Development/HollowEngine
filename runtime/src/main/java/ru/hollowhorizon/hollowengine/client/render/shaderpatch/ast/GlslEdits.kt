package ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast

import io.github.douira.glsl_transformer.ast.node.TranslationUnit
import io.github.douira.glsl_transformer.ast.node.abstract_node.ASTNode
import io.github.douira.glsl_transformer.ast.node.expression.Expression
import io.github.douira.glsl_transformer.ast.node.expression.ReferenceExpression
import io.github.douira.glsl_transformer.ast.node.expression.unary.FunctionCallExpression
import io.github.douira.glsl_transformer.ast.node.external_declaration.ExtensionDirective
import io.github.douira.glsl_transformer.ast.node.external_declaration.ExternalDeclaration
import io.github.douira.glsl_transformer.ast.node.external_declaration.FunctionDefinition
import io.github.douira.glsl_transformer.ast.node.statement.CompoundStatement
import io.github.douira.glsl_transformer.ast.node.statement.Statement
import io.github.douira.glsl_transformer.ast.node.statement.loop.LoopStatement
import io.github.douira.glsl_transformer.ast.node.statement.selection.SelectionStatement
import io.github.douira.glsl_transformer.ast.node.statement.terminal.*
import io.github.douira.glsl_transformer.ast.print.ASTPrinter
import io.github.douira.glsl_transformer.ast.transform.ASTInjectionPoint
import io.github.douira.glsl_transformer.ast.traversal.ASTVoidVisitor

/** Keeps insertions in request order at each original statement boundary. */
internal class GlslEdits(private val source: String, val preserveLineDirectives: Boolean) {
    val parser = GlslParser(source)
    val unit = parser.unit(source)
    private val outputDirectives = parser.outputDirectives()
    val calls = mutableListOf<FunctionCallExpression>()
    val references = mutableMapOf<String, MutableList<ReferenceExpression>>()
    private val extensions = linkedMapOf<String, ExtensionDirective>()
    private val earlyDeclarations = mutableListOf<ExternalDeclaration>()
    private val beforeMain = mutableListOf<ExternalDeclaration>()
    private val declarations = mutableListOf<ExternalDeclaration>()
    private val replacements = linkedMapOf<Expression, Expression>()
    private val removals = linkedSetOf<ASTNode>()
    private val retiredNames = mutableMapOf<String, MutableSet<ASTNode>>()
    private val bodies = linkedMapOf<CompoundStatement, CompoundStatement>()
    private val wrapped = linkedMapOf<Statement, CompoundStatement>()
    private val insertions = linkedMapOf<CompoundStatement, MutableMap<Int, MutableList<Statement>>>()
    private var printed: String? = null

    init {
        object : ASTVoidVisitor() {
            override fun visitVoid(node: ASTNode) {
                when (node) {
                    is FunctionCallExpression -> if (node.functionName != null) calls += node
                    is ReferenceExpression -> references.getOrPut(node.identifier.name) { mutableListOf() } += node
                }
            }
        }.visit(unit)
    }

    private fun checkOpen() = check(printed == null) { "Cannot modify a printed GLSL stage" }

    fun declare(nodes: List<ExternalDeclaration>, placement: GlslPlacement) {
        checkOpen()
        val requested = linkedMapOf<String, ExtensionDirective>()
        for (extension in nodes.filterIsInstance<ExtensionDirective>()) {
            val name = extension.name
            require(name != "all") { "A shader module cannot change all GLSL extensions" }
            val previous = requested[name] ?: extensions[name] ?: unit.children.lastOrNull {
                it is ExtensionDirective && (it.name == name || it.name == "all")
            } as? ExtensionDirective
            require(previous == null || previous.name == "all" || previous.behavior == extension.behavior) {
                "Conflicting GLSL extension directives for '$name'"
            }
            if (previous?.name != name) requested[name] = extension
        }
        extensions.putAll(requested)
        val target = when (placement) {
            GlslPlacement.BEFORE_GLOBALS -> earlyDeclarations
            GlslPlacement.BEFORE_FUNCTIONS -> declarations
            GlslPlacement.BEFORE_MAIN -> beforeMain
        }
        nodes.filterNotTo(target) { it is ExtensionDirective }
    }

    fun replace(node: Expression, source: String) {
        checkOpen()
        require(replacements.keys.none { it.hasAncestor(node) || node.hasAncestor(it) }) {
            "Overlapping replacements for '${ASTPrinter.printCompact(node)}'"
        }
        replacements[node] = parser.expression(source)
    }

    fun remove(node: ASTNode) {
        checkOpen()
        require(removals.none { it.hasAncestor(node) || node.hasAncestor(it) }) { "Overlapping removals" }
        removals += node
    }

    fun retire(scope: ASTNode, names: Collection<String>) {
        checkOpen()
        for (name in names) retiredNames.getOrPut(name) { mutableSetOf() }.add(scope)
    }

    fun body(function: FunctionDefinition, code: String) {
        checkOpen()
        require(bodies.putIfAbsent(function.body, parser.block(code)) == null) { "Conflicting function bodies" }
    }

    fun insertAtStatement(expression: Expression, code: String, after: Boolean) {
        checkOpen()
        val statement = requireNotNull(expression.getAncestor(Statement::class.java)) {
            "The expression is outside a function body"
        }
        require(
            !after || statement !is ReturnStatement && statement !is DiscardStatement &&
                    statement !is ContinueStatement && statement !is BreakStatement
        ) {
            "Cannot insert code after a control transfer"
        }
        val parent = statement.parent
        val body = when (parent) {
            is CompoundStatement -> parent
            is SelectionStatement, is LoopStatement -> wrapped.getOrPut(statement) { parser.block("") }
            else -> error("Cannot insert statements in ${parent.javaClass.simpleName}")
        }
        val index = if (body === parent) body.statements.indexOf(statement) else 0
        insert(body, if (after) index + 1 else index, code)
    }

    fun insert(body: CompoundStatement, index: Int, code: String) {
        checkOpen()
        val statements = parser.block(code).statements
        require(statements.isNotEmpty()) { "Expected at least one GLSL statement" }
        val boundaries = insertions.getOrPut(body) { mutableMapOf() }
        boundaries.getOrPut(index) { mutableListOf() }.addAll(statements)
    }

    fun print(): String {
        printed?.let { return it }
        if (beforeMain.isEmpty() && bodies.isEmpty() && extensions.isEmpty() && earlyDeclarations.isEmpty() && declarations.isEmpty() &&
            replacements.isEmpty() && insertions.isEmpty() && removals.isEmpty()
        ) {
            printed = source
            return source
        }
        for (removed in removals) {
            require(replacements.keys.none { it.hasAncestor(removed) } &&
                    insertions.keys.none { it.hasAncestor(removed) } &&
                    bodies.keys.none { it.hasAncestor(removed) || removed.hasAncestor(it) }) {
                "Edits inside a removed statement"
            }
        }
        if (beforeMain.isNotEmpty()) {
            val index = unit.children.indexOfFirst { it is FunctionDefinition && it.functionPrototype.name.name == "main" }
            require(index >= 0) { "A declaration requires a main function" }
            unit.children.addAll(index, beforeMain)
        }
        unit.injectNodes(ASTInjectionPoint.BEFORE_FUNCTIONS, declarations)
        unit.injectNodes(ASTInjectionPoint.BEFORE_DECLARATIONS, earlyDeclarations)
        unit.injectNodes(ASTInjectionPoint.BEFORE_DECLARATIONS, extensions.values)
        for ((body, replacement) in bodies) {
            require(insertions.keys.none { it === body || it.hasAncestor(body) } &&
                    replacements.keys.none { it.hasAncestor(body) }) { "Edits inside a replaced function body" }
            check(body.replaceByAndDelete(replacement))
        }
        for ((target, replacement) in replacements) check(target.replaceByAndDelete(replacement))
        for ((statement, body) in wrapped) {
            check(statement.replaceBy(body))
            body.statements.add(statement)
        }
        for ((body, boundaries) in insertions) {
            for (index in boundaries.keys.sortedDescending()) {
                body.statements.addAll(index, boundaries.getValue(index))
            }
        }
        for (node in removals) check(node.detachAndDelete())
        if (retiredNames.isNotEmpty()) {
            object : ASTVoidVisitor() {
                override fun visitVoid(node: ASTNode) {
                    if (node !is ReferenceExpression) return
                    val scopes = retiredNames[node.identifier.name] ?: return
                    require(scopes.none { node.hasAncestor(it) }) { "Removed declaration still in use: ${node.identifier.name}" }
                }
            }.visit(unit)
        }
        val output =
            if (preserveLineDirectives) ASTPrinter.printIndentedAnnotated(unit) else ASTPrinter.printIndented(unit)
        val result = if (outputDirectives.isEmpty()) output else buildString {
            appendLine(output)
            outputDirectives.forEach { appendLine(it) }
        }
        printed = result
        return result
    }
}
