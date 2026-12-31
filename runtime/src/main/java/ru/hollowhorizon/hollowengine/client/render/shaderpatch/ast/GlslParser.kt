package ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast

import io.github.douira.glsl_transformer.GLSLLexer
import io.github.douira.glsl_transformer.ast.node.TranslationUnit
import io.github.douira.glsl_transformer.ast.node.Version
import io.github.douira.glsl_transformer.ast.node.expression.Expression
import io.github.douira.glsl_transformer.ast.node.statement.CompoundStatement
import io.github.douira.glsl_transformer.ast.query.RootSupplier
import io.github.douira.glsl_transformer.ast.transform.ASTParser
import org.antlr.v4.runtime.BufferedTokenStream
import org.antlr.v4.runtime.CharStreams
import org.antlr.v4.runtime.CommonTokenStream
import org.antlr.v4.runtime.Token

internal class GlslParser(source: String) {
    private val reader = ASTParser().apply {
        setParsingCacheStrategy(ASTParser.ParsingCacheStrategy.NONE)
        setASTCacheStrategy(ASTParser.ASTCacheStrategy.NONE)
        setParseLineDirectives(true)
        lexer.removeErrorListeners()
        parser.removeErrorListeners()
        lexer.version = sourceVersion(source)
    }

    private fun sourceVersion(source: String): Version {
        val tokens = CommonTokenStream(GLSLLexer(CharStreams.fromString(source)))
        if (tokens.LA(1) != GLSLLexer.NR || tokens.LA(2) != GLSLLexer.NR_VERSION) return Version.GLSL11
        return Version.fromNumber(tokens.LT(3).text.toInt())
    }

    private inline fun <T> parse(build: ASTParser.() -> T): T = synchronized(buildLock) {
        val result = reader.build()
        val tokens = reader.parser.tokenStream as BufferedTokenStream
        require(tokens.LA(1) == Token.EOF) { "Unexpected token '${tokens.LT(1).text}' after GLSL fragment" }
        val unresolved = tokens.tokens.firstOrNull { it.type == GLSLLexer.PP_ENTER_MODE }
        require(unresolved == null) { "Preprocess GLSL before patching '${unresolved?.text}' at line ${unresolved?.line}" }
        result
    }

    fun unit(source: String): TranslationUnit = parse {
        parseTranslationUnit(RootSupplier.EMPTY, "$source\n")
    }

    /** Iris reads these comments in source order before linking a newly added pass. */
    fun outputDirectives(): List<String> = (reader.parser.tokenStream as BufferedTokenStream).tokens
        .filter { it.type == GLSLLexer.BLOCK_COMMENT }
        .mapNotNull { token ->
            val content = token.text.removePrefix("/*").trimStart()
            token.text.takeIf { content.startsWith("DRAWBUFFERS:") || content.startsWith("RENDERTARGETS:") }
        }

    fun block(source: String): CompoundStatement = parse {
        parseStatement(RootSupplier.EMPTY, "{\n$source\n}") as CompoundStatement
    }

    fun expression(source: String): Expression = parse {
        parseExpression(RootSupplier.EMPTY, "($source\n)")
    }

    private companion object {
        val buildLock = Any()
    }
}
