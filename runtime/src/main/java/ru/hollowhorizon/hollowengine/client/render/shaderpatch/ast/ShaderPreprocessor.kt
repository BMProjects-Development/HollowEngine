package ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast

import io.github.douira.glsl_transformer.ast.node.Identifier
import org.anarres.cpp.Feature
import org.anarres.cpp.LexerException
import org.anarres.cpp.Preprocessor
import org.anarres.cpp.Token

/** Expands active GLSL branches before AST matching. The only include roots are the supplied modules. */
object ShaderPreprocessor {
    fun expand(source: String): String = expand(source, emptyMap())

    fun expand(source: String, modules: Map<String, String>): String = expand(source) {
        modules.forEach { (name, body) -> module(name, body) }
    }

    fun expand(source: String, configure: ShaderDirectives.() -> Unit): String =
        expand(source, true, configure)

    fun expand(source: String, preserveLineDirectives: Boolean, configure: ShaderDirectives.() -> Unit = {}): String =
        preprocess(source, null, preserveLineDirectives, configure)

    internal fun preprocess(
        source: String,
        host: ShaderVersion?,
        preserveLineDirectives: Boolean,
        configure: ShaderDirectives.() -> Unit,
    ): String {
        val inputs = ShaderDirectives().apply(configure)
        return try {
            Preprocessor().use { processor ->
                processor.fileSystem = ShaderModules(inputs.modules)
                processor.systemIncludePath = listOf("")
                processor.addFeature(Feature.KEEPCOMMENTS)
                val root = ShaderLexer(source)
                val declared = if (host == null) root.takeVersion() else null
                val version = host ?: declared
                processor.addMacro("__VERSION__", version?.number?.toString() ?: "110")
                when (version?.profile) {
                    "core" -> processor.addMacro("GL_core_profile")
                    "compatibility" -> processor.addMacro("GL_compatibility_profile")
                    "es" -> processor.addMacro("GL_ES")
                }
                inputs.defines.forEach { (name, value) -> processor.addMacro(name, value) }
                if (inputs.prelude.isNotEmpty()) processor.addInput(ShaderLexer(inputs.prelude.toString()))
                if (!root.exhausted) processor.addInput(root)
                buildString {
                    if (declared != null) appendLine(declared.source)
                    while (true) {
                        val token = processor.token()
                        if (token.type == Token.EOF) break
                        require(token.type != Token.INVALID) { "Invalid GLSL token at line ${token.line}" }
                        require(token.value != GlslDirective.VERSION) { "Unexpected #version at line ${token.line}" }
                        if (token.value == GlslDirective.LINE) {
                            val arguments = processor.lineArguments()
                            if (preserveLineDirectives) append("#line ").append(arguments.joinToString(" "))
                            appendLine()
                        } else append(token.text)
                    }
                }
            }
        } catch (error: LexerException) {
            throw IllegalArgumentException("GLSL preprocessing failed: ${error.message}", error)
        }
    }

    private fun Preprocessor.lineArguments(): List<String> = buildList {
        while (true) {
            val argument = token()
            when (argument.type) {
                Token.NL, Token.EOF -> break
                Token.WHITESPACE, Token.CCOMMENT, Token.CPPCOMMENT -> Unit
                Token.NUMBER, Token.STRING -> add(argument.text)
                else -> error("Invalid #line argument '${argument.text}'")
            }
        }
        require(size in 1..2 && first().toIntOrNull() != null) { "Invalid #line directive" }
    }
}

enum class ExtensionBehavior { REQUIRE, ENABLE, WARN, DISABLE }

/** Modules are available by name. Explicit includes and extensions precede the stage body in declaration order. */
class ShaderDirectives internal constructor() {
    internal val modules = linkedMapOf<String, String>()
    internal val defines = linkedMapOf<String, String>()
    internal val prelude = StringBuilder()

    fun module(path: String, source: String) {
        val key = modulePath(path)
        require(key.isNotBlank()) { "Empty shader module path" }
        require(modules.putIfAbsent(key, source) == null) { "Duplicate shader module '$key'" }
    }

    fun define(name: String, value: String = "1") {
        Identifier.validateContents(name)
        require('\n' !in value && '\r' !in value) { "Expected one macro value for $name" }
        require(defines.putIfAbsent(name, value) == null) { "Duplicate shader macro '$name'" }
    }

    fun include(path: String) {
        prelude.appendLine("#include \"${modulePath(path)}\"")
    }

    fun extension(name: String, behavior: ExtensionBehavior = ExtensionBehavior.ENABLE) {
        Identifier.validateContents(name)
        prelude.appendLine("#extension $name : ${behavior.name.lowercase()}")
    }
}
