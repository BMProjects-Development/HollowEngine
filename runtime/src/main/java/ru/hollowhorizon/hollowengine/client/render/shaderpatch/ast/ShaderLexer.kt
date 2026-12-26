package ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast

import org.anarres.cpp.StringLexerSource
import org.anarres.cpp.Token

internal enum class GlslDirective { VERSION, EXTENSION, LINE, PRAGMA }

internal data class ShaderVersion(val number: Int, val explicitProfile: String?) {
    val source: String get() = "#version $number" + (explicitProfile?.let { " $it" } ?: "")
    val profile: String? get() = explicitProfile ?: when {
        number == 100 -> "es"
        number >= 150 -> "core"
        else -> null
    }
}

/** Preserves GLSL directives as tokens so JCPP still controls their conditional visibility. */
internal class ShaderLexer(
    text: String,
    private val module: String? = null,
    private val onClose: () -> Unit = {},
) : StringLexerSource(text.removePrefix("\uFEFF").trimEnd('\u0000') + "\n", true) {
    private val pending = ArrayDeque<Token>()
    private val conditionals = ArrayDeque<Int>()
    var exhausted = false
        private set

    override fun getPath(): String? = module
    override fun getName(): String = module ?: "<shader>"

    override fun close() {
        super.close()
        onClose()
    }

    fun takeVersion(): ShaderVersion? {
        val leading = mutableListOf<Token>()
        while (true) {
            val current = token()
            if (current.value == GlslDirective.VERSION) {
                val words = mutableListOf<String>()
                while (true) {
                    val argument = token()
                    if (argument.type == Token.NL || argument.type == Token.EOF) break
                    if (!argument.trivia) words += argument.text
                }
                val number = words.firstOrNull()?.toIntOrNull()
                require(number != null && words.size <= 2) { "Invalid GLSL version at line ${current.line}" }
                val profile = words.getOrNull(1)
                require(profile == null || profile == "core" || profile == "compatibility" || profile == "es") {
                    "Invalid GLSL profile '$profile'"
                }
                pending.addAll(0, leading)
                return ShaderVersion(number, profile)
            }
            leading += current
            if (current.type != Token.NL && !current.trivia) {
                pending.addAll(0, leading)
                return null
            }
        }
    }

    override fun token(): Token {
        pending.removeFirstOrNull()?.let { return it }
        val token = super.token()
        if (token.type == Token.EOF) {
            exhausted = true
            require(conditionals.isEmpty()) { "Unclosed conditional in $name at line ${conditionals.last()}" }
        }
        if (token.type != Token.HASH) return token

        var keyword = super.token()
        while (keyword.trivia) keyword = super.token()
        val directive = when (keyword.text) {
            "version" -> GlslDirective.VERSION
            "extension" -> GlslDirective.EXTENSION
            "line" -> GlslDirective.LINE
            "pragma" -> GlslDirective.PRAGMA
            else -> null
        }
        if (directive != null) {
            return Token(Token.HEADER, token.line, token.column, "#${keyword.text}", directive)
        }
        when (keyword.text) {
            "if", "ifdef", "ifndef" -> conditionals.addLast(token.line)
            "endif" -> require(conditionals.removeLastOrNull() != null) { "Unexpected #endif in $name at line ${token.line}" }
            "else", "elif" -> require(conditionals.isNotEmpty()) { "Unexpected #${keyword.text} in $name at line ${token.line}" }
        }
        pending.addLast(keyword)
        return token
    }

    private val Token.trivia: Boolean
        get() = type == Token.WHITESPACE || type == Token.CCOMMENT || type == Token.CPPCOMMENT
}
