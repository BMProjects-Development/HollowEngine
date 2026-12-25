import ru.hollowhorizon.hollowengine.common.ScriptingEnvironmentImpl
import ru.hollowhorizon.hollowengine.common.scripting.source.ProjectScriptSource
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptRegistry
import java.io.File

internal class AnalysisEnvironmentTestFixture(
    private val createEnvironment: () -> ScriptingEnvironmentImpl,
) {
    lateinit var environment: ScriptingEnvironmentImpl
        private set
    private var previousProject: ProjectScriptSource? = null

    fun start() {
        previousProject = ScriptRegistry.project
        val root = File("hollowengine")
        root.resolve("META-INF").mkdirs()
        root.resolve("META-INF/plugin.properties").writeText("id=test-project\n")
        root.resolve("scripts").mkdirs()
        ScriptRegistry.reloadProject(ProjectScriptSource.load(root))
        environment = createEnvironment()
    }

    fun reset() {
        val analyzer = environment.analyzer
        val files = analyzer.fileCache.values.flatMap { cached -> cached.relatedFiles }
        analyzer.fileCache.clear()
        files.asReversed().forEach(analyzer::cleanupFile)
        File("hollowengine/scripts").deleteRecursively()
        File("hollowengine/scripts").mkdirs()
    }

    fun close() {
        environment.close()
        File("hollowengine").deleteRecursively()
        ScriptRegistry.reloadProject(previousProject)
    }
}
