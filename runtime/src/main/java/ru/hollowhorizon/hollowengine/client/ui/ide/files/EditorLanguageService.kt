package ru.hollowhorizon.hollowengine.client.ui.ide.files

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.common.scripting.ScriptingEnvironment
import ru.hollowhorizon.hollowengine.common.scripting.ide.*
import ru.hollowhorizon.hollowengine.common.scripting.ide.ui.HssScriptingAnalyzer

interface EditorLanguageService {
    val analyzer: ScriptingAnalyzer
}

fun EditorLanguageService(extension: String): EditorLanguageService {
    return when (extension) {
        "kt", "kts" -> KotlinEditorLanguageService
        "java" -> JavaEditorLanguageService
        "json" -> JsonEditorLanguageService
        "hss" -> HssEditorLanguageService
        "slang" -> SlangEditorLanguageService
        else -> error("Unsupported language: $extension")
    }
}

object KotlinEditorLanguageService : EditorLanguageService {
    override val analyzer: ScriptingAnalyzer
        get() = ScriptingEnvironment.currentOrNull()?.analyzer ?: UnavailableKotlinScriptingAnalyzer
}

object JavaEditorLanguageService : EditorLanguageService {
    override val analyzer: ScriptingAnalyzer
        get() = ScriptingEnvironment.currentOrNull()?.javaAnalyzer ?: JavaScriptingAnalyzer
}

object SlangEditorLanguageService : EditorLanguageService {
    override val analyzer: ScriptingAnalyzer = SlangFileAnalyzer(ShaderMaterials::moduleSource)
}

object PlainEditorLanguageService : EditorLanguageService {
    override val analyzer: ScriptingAnalyzer
        get() = PlainTextScriptingAnalyzer
}

object JsonEditorLanguageService : EditorLanguageService {
    override val analyzer: ScriptingAnalyzer
        get() = JsonScriptingAnalyzer
}

object HssEditorLanguageService : EditorLanguageService {
    override val analyzer: ScriptingAnalyzer by derivedStateOf {
        ShaderMaterials.version
        object : ScriptingAnalyzer by HssScriptingAnalyzer {}
    }
}

/**
 * A language an addon contributes to the editor through `registerIdeLanguage`. It takes precedence
 * over the built-in languages for the paths it [matches].
 */
class HollowIdeLanguageService(
    val id: String,
    private val matcher: (path: String) -> Boolean,
    private val analyzerProvider: () -> ScriptingAnalyzer,
) : EditorLanguageService {
    init {
        require(id.isNotBlank()) { "IDE language ID cannot be blank" }
    }

    override val analyzer: ScriptingAnalyzer
        get() = analyzerProvider()

    fun matches(path: String): Boolean = matcher(path)

    companion object {
        fun extensions(
            id: String,
            extensions: Collection<String>,
            analyzer: () -> ScriptingAnalyzer,
        ): HollowIdeLanguageService {
            val normalized =
                extensions.map { it.trim().removePrefix(".").lowercase() }.filter(String::isNotBlank).distinct()
            require(normalized.isNotEmpty()) { "At least one language extension is required" }
            return HollowIdeLanguageService(
                id = id,
                matcher = { path -> pathExtension(path) in normalized },
                analyzerProvider = analyzer,
            )
        }
    }
}

internal fun pathExtension(path: String): String {
    val fileName = path.substringBefore('?').substringBefore('#').substringAfterLast('/')
    return fileName.substringAfterLast('.', "").lowercase()
}
